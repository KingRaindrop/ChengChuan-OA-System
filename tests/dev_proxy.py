"""Verify the documented local Vite -> Java development path with synthetic data."""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import urllib.request


ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"


@contextmanager
def local_server(command, cwd, port):
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith(
        ("SPRING_", "SERVER_", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))}
    with subprocess.Popen(command, cwd=cwd, env=env, stdout=subprocess.DEVNULL,
                          creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0) as proc:
        try:
            for _ in range(180):
                if proc.poll() is not None:
                    raise RuntimeError(f"Local test server exited before listening on port {port}")
                try:
                    with socket.create_connection((HOST, port), timeout=.5):
                        break
                except OSError:
                    time.sleep(.2)
            else:
                raise TimeoutError("Local development server startup timed out")
            yield
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(15)
                except subprocess.TimeoutExpired:
                    proc.kill()


def main():
    if not __debug__:
        raise SystemExit("Run with assertions enabled")
    with socket.socket() as backend, socket.socket() as frontend:
        backend.bind((HOST, 8080))
        frontend.bind((HOST, 0))
        port = frontend.getsockname()[1]
    origin = f"http://{HOST}:{port}"
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    java = ["java", "-cp", str(ROOT / "server/build/install/oas-pilot/lib/*"),
            "com.group.oa.OaApplication", "--server.port=8080",
            "--spring.datasource.url=jdbc:h2:mem:dev_proxy;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"]
    vite = ["node", "node_modules/vite/bin/vite.js", "--strictPort", "--port", str(port)]
    with tempfile.TemporaryDirectory(prefix="oa-dev-") as tmp, local_server(java, tmp, 8080), \
            local_server(vite, ROOT / "web", port):
        with http.open(origin + "/", timeout=10) as page:
            assert page.status == 200
        login = urllib.request.Request(origin + "/api/v1/demo/session", data=b'{"assignmentId":"ma"}',
                                       headers={"Origin": origin, "Content-Type": "application/json"})
        with http.open(login, timeout=10) as reply:
            token = json.load(reply)["token"]
        home = urllib.request.Request(origin + "/api/v1/workspace",
                                      headers={"Authorization": "Bearer " + token})
        with http.open(home, timeout=10) as reply:
            assert json.load(reply)["actor"]["assignmentId"] == "ma"
    print("Development proxy passed. Local page, same-origin session and workspace verified.")


if __name__ == "__main__":
    main()
