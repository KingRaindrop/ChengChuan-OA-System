"""Exercise the Windows delivery ZIP, then restore a stopped H2 backup on another port."""
from pathlib import Path
import argparse
import ctypes
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
import uuid
import zipfile
import psutil
from seal_distribution import PILOT05, check_digest, check_error_pages

ROOT = Path(__file__).resolve().parents[1]
ZIP = ROOT / "output/oas-pilot-04.zip"
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def run_copy(folder, original, pilot05):
    port = 18080 if original else 18081
    url = f"http://127.0.0.1:{port}"
    app = folder / "oas-pilot"
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", port))
    command = (["cmd.exe", "/d", "/c", "Start-OA.cmd"] if original else
               ["java", "-cp", "lib/*", "com.group.oa.OaApplication",
                "--server.address=127.0.0.1", f"--server.port={port}"])

    def api(path, token="", body=None):
        headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
        if token:
            headers["Authorization"] = "Bearer " + token
        payload = None if body is None else json.dumps(body).encode()
        with HTTP.open(urllib.request.Request(url + "/api/v1/" + path, payload, headers), timeout=6) as r:
            return json.load(r)

    log = folder / "boot.log"
    with log.open("wb") as out:
        proc = subprocess.Popen(command, cwd=app, stdin=subprocess.PIPE, stdout=out,
                                stderr=subprocess.STDOUT)
        jvm = None
        try:
            for _ in range(180):
                if proc.poll() is not None:
                    raise RuntimeError(log.read_text(errors="ignore")[-1200:])
                if b"Started OaApplication" in log.read_bytes():
                    break
                time.sleep(.25)
            else:
                raise TimeoutError(log.read_text(errors="ignore")[-1200:])
            parent = psutil.Process(proc.pid)
            jvm = next(p for p in [parent, *parent.children()] if p.name().lower() == "java.exe")
            listeners = {(k.laddr.ip, k.laddr.port) for k in jvm.net_connections("tcp")
                         if k.status == "LISTEN"}
            assert listeners == {("127.0.0.1", port)}, listeners
            powershell = ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command"]
            reported = subprocess.check_output([*powershell,
                r"netstat.exe -ano -p TCP | Select-String ':1808[01]\s'"], timeout=15)
            assert f"127.0.0.1:{port}".encode() in reported
            status = subprocess.check_output([*powershell,
                f"(Invoke-WebRequest -UseBasicParsing {url}/).StatusCode"], timeout=20)
            assert status.strip() == b"200"
            with HTTP.open(url + "/", timeout=6) as r:
                assert r.status == 200 and b"/assets/" in r.read()
            if pilot05:
                check_error_pages(url)
            token = api("demo/session", body={"assignmentId": "ma"})["token"]
            state = api("workspace", token)
            assert "沈清和" in json.dumps(state["actor"], ensure_ascii=False)
            ids = sorted(t["id"] for t in state["tasks"])
            assert len(ids) == 4 and len(state["calendar"]["items"]) == 3
            if original:
                assert "team" in state["governance"]["layout"]
                api("actions/gov.toggle", token, {"id": "team"})
            assert api("workspace", token)["governance"]["layout"] == ["schedule"]
            print(url, "HTTP 200 / manager / 4 tasks / 3 entries / adjusted layout confirmed")
            return ids
        finally:
            # Only signal the private, hidden console owned by this test.
            if proc.poll() is None:
                children = psutil.Process(proc.pid).children(recursive=True)
                allowed = {os.getpid(), proc.pid, *(p.pid for p in children)}
                console = (ctypes.c_uint * 32)()
                n = ctypes.windll.kernel32.GetConsoleProcessList(console, 32)
                try:
                    if not (1 < n <= 32 and set(console[:n]) <= allowed):
                        raise RuntimeError("Not in a dedicated test console")
                    if not ctypes.windll.kernel32.GenerateConsoleCtrlEvent(0, 0):
                        raise RuntimeError("Could not send Ctrl+C to test console")
                    if jvm is not None:
                        jvm.wait(18)
                    try:
                        proc.communicate(input=b"Y\r\n", timeout=2)
                    except subprocess.TimeoutExpired:
                        # cmd may still be waiting at its interactive "Terminate batch job?" prompt.
                        if not original or jvm is None or jvm.is_running():
                            raise
                except Exception:
                    print(log.read_bytes()[-1100:])
                    raise
                finally:
                    for p in children:
                        if p.is_running():
                            p.terminate()
                            p.wait(10)
                    if proc.poll() is None:
                        proc.terminate()
                        proc.wait(10)
                assert b"Shutdown completed" in log.read_bytes(), "H2 pool did not close cleanly"


def main(pilot05):
    archive = PILOT05 if pilot05 else ZIP
    check_digest(archive)
    with tempfile.TemporaryDirectory(prefix="OA deployment ") as tmp:
        root = Path(tmp)
        with zipfile.ZipFile(archive) as z:
            assert z.testzip() is None and not any(".oa-data" in name for name in z.namelist())
        for name in ("install", "restored"):
            (root / name).mkdir()
            subprocess.run(["tar.exe", "-xf", archive, "-C", root/name], check=True)
        ids = run_copy(root / "install", True, pilot05)
        data = Path("oas-pilot/.oa-data")
        assert (root / "install" / data / "oa.mv.db").is_file()
        shutil.copytree(root / "install" / data, root / "backup")
        shutil.copytree(root / "backup", root / "restored" / data)
        recovered = run_copy(root / "restored", False, pilot05)
        assert ids == recovered
        print("ZIP digest, clean shutdown, offline copy, restored IDs and settings passed")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Assertions are required. Run without -O.")
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--pilot05", action="store_true", help="Check the 05 ZIP instead of 04")
    parser.add_argument("--in-private-console", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    if os.name != "nt":
        sys.exit("This distribution test uses Windows tar.exe and Start-OA.cmd")
    if args.in_private_console:
        # A launcher might otherwise pass an inherited CTRL_C ignore flag to the JVM.
        if not ctypes.windll.kernel32.SetConsoleCtrlHandler(None, False):
            sys.exit("Could not initialise the test console")
        signal.signal(signal.SIGINT, lambda *_: None)
        main(args.pilot05)
    else:
        result = subprocess.run([sys.executable, "-X", "utf8", str(Path(__file__).resolve()),
                                 "--in-private-console", *sys.argv[1:]], creationflags=subprocess.CREATE_NO_WINDOW,
                                capture_output=True, encoding="utf-8", errors="replace")
        print(result.stdout, end="")
        print(result.stderr, end="", file=sys.stderr)
        sys.exit(result.returncode)
