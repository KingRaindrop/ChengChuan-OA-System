"""Check the packaged distribution, optional earlier distribution, and restart safety locally."""
from pathlib import Path
import argparse
import hashlib
import io
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
import urllib.error
import uuid
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ARCHIVE = ROOT / "server/build/distributions/oas-pilot.zip"
PILOT05 = ROOT / "output/oas-pilot-05.zip"
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def check_digest(archive):
    expected = archive.with_suffix(".zip.sha256").read_text(encoding="utf8").split()[0]
    actual = hashlib.sha256(archive.read_bytes()).hexdigest().upper()
    assert actual == expected.upper(), f"Wrong package checksum for {archive.name}"
    print("Verified", archive.name, actual)


def check_error_pages(base):
    """Exercise actual error dispatch, including a missing immutable-looking asset."""
    for name, marker in (("status-page.js", b"copy-id"), ("status-page.css", b"--oa-"),
                         ("tokens.css", b"--oa-primary")):
        with HTTP.open(base + "/" + name, timeout=6) as response:
            types = {"text/javascript", "application/javascript"} if name.endswith(".js") else {"text/css"}
            assert response.status == 200 and response.headers.get_content_type() in types, name
            assert marker in response.read(), name
    supplied = str(uuid.uuid4())
    ids = set()
    for path in ("/missing-office", "/api/v1/missing-office", "/assets/missing-office-0123456789ab.js"):
        req = urllib.request.Request(base + path + "?private=internal-marker",
                                     headers={"Accept":"text/html", "X-Request-Id":supplied})
        try:
            with HTTP.open(req, timeout=6) as response:
                raise AssertionError(f"Missing route returned {response.status}")
        except urllib.error.HTTPError as error:
            with error:
                assert error.code == 404
                assert error.headers.get_all("Cache-Control") == ["no-store"]
                rid = error.headers["X-Request-Id"]
                assert error.headers.get_all("X-Request-Id") == [rid]
                assert rid == str(uuid.UUID(rid)) and rid != supplied and rid not in ids
                ids.add(rid)
                body = error.read().decode("utf8")
                for unsafe in ("missing-office", "internal-marker", supplied, "Exception", "StackTrace"):
                    assert unsafe not in body, "Reflected request or exception details"
                if path.startswith("/api/"):
                    assert error.headers.get_content_type() == "application/json"
                    assert json.loads(body) == {"code":"NOT_FOUND", "requestId":rid}
                else:
                    assert error.headers.get_content_type() == "text/html"
                    for item in ('data-status="404"', 'href="/"', '/tokens.css', '/status-page.css',
                                 '/status-page.js', rid):
                        assert item in body, "Missing recovery page content"
    print("Status assets, private HTML/API 404 responses and request IDs verified")


def check(archive, legacy, pilot05):
    with tempfile.TemporaryDirectory(prefix="seal-package-") as temp:
        work = Path(temp)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1",0))
            port = sock.getsockname()[1]
        base = f"http://127.0.0.1:{port}"
        def api(path, token="", body=None):
            headers={"Content-Type":"application/json","Idempotency-Key":str(uuid.uuid4())}
            if token:
                headers["Authorization"]="Bearer "+token
            content = None if body is None else json.dumps(body).encode()
            req=urllib.request.Request(base+"/api/v1/"+path,data=content,headers=headers)
            with HTTP.open(req,timeout=6) as r:
                return json.load(r)
        def login(seat):
            return api("demo/session",body={"assignmentId":seat})["token"]
        def act(token, action, **payload):
            return api("actions/seal."+action,token,payload)["result"]["id"]

        # Use an isolated persistent H2 directory for all three processes.
        versions = [("current",archive),("restart",archive)]
        if legacy:
            versions.insert(0,("legacy",legacy))
        ids = None
        for version,path in versions:
            with zipfile.ZipFile(path) as bundle:
                assert bundle.testzip() is None
                for entry in bundle.namelist():
                    assert ".oa-data" not in entry and ".mv.db" not in entry
                    assert not Path(entry).is_absolute() and ".." not in Path(entry).parts
                for item in ["Start-OA.cmd","README.md","lib/oas-pilot.jar"]:
                    assert "oas-pilot/"+item in bundle.namelist()
                if version == "legacy":
                    with zipfile.ZipFile(io.BytesIO(bundle.read("oas-pilot/lib/oas-pilot.jar"))) as jar:
                        scoped_session = b"scope_digest" in jar.read("core.sql")
                else:
                    assert bundle.read("oas-pilot/README.md")== (ROOT/"server/src/dist/README.md").read_bytes()
                    with zipfile.ZipFile(io.BytesIO(bundle.read("oas-pilot/lib/oas-pilot.jar"))) as jar:
                        for script in (ROOT/"server/src/main/resources").glob("*.sql"):
                            assert jar.read(script.name)==script.read_bytes()
                        if pilot05:
                            for source in ["public/status-page.js","public/status-page.css","src/tokens.css"]:
                                assert jar.read("static/"+Path(source).name)==(ROOT/"web"/source).read_bytes()
                        for resource in (ROOT/"web/dist").rglob("*"):
                            if resource.is_file():
                                name=resource.relative_to(ROOT/"web/dist").as_posix()
                                assert resource.read_bytes()==jar.read("static/"+name)
                bundle.extractall(work/version)
            lib=(work/version/"oas-pilot/lib").resolve()
            proc=subprocess.Popen(["java","-cp",str(lib/"*"),"com.group.oa.OaApplication",
                f"--server.port={port}","--logging.level.root=WARN","--spring.main.banner-mode=off"],
                cwd=work,creationflags=subprocess.CREATE_NO_WINDOW if os.name=="nt" else 0)
            try:
                for n in range(180):
                    if proc.poll() is not None:
                        raise RuntimeError("Service exited")
                    try:
                        manager=login("ma")
                        break
                    except OSError:
                        time.sleep(0.25)
                else:
                    raise TimeoutError("startup")
                state=api("workspace",manager)
                if version=="current" and legacy:
                    if scoped_session:
                        # 04 already bound the session to this unchanged identity and scope.
                        assert api("workspace",legacy_token)["actor"]==state["actor"]
                        print("Scoped session still belongs to its original manager")
                    else:
                        try:
                            api("workspace",legacy_token)
                        except urllib.error.HTTPError as error:
                            with error:
                                assert error.code==401 and json.load(error)["code"]=="SESSION_EXPIRED"
                        else:
                            raise AssertionError("An unscoped pre-upgrade session was accepted")
                        print("Unscoped pre-upgrade session rejected")
                if version!="legacy":
                    assert len(state["demoActors"])==11
                    if pilot05:
                        check_error_pages(base)
                with HTTP.open(base+"/",timeout=6) as index:
                    assert index.status==200
                initial=[q["id"] for q in state["tasks"] if q["kind"]!="SEAL"]
                assert len(initial)==4 and len(state["calendar"]["items"])==3
                if ids is None:
                    ids=initial
                assert ids==initial
                if version=="legacy":
                    legacy_token=manager
                    time.sleep(1)  # The earlier pilot used a delayed file flush.
                    print("Previous package: initial IDs retained for migration check")
                    continue
                assert len(state["seal"]["registry"]["seals"])==2
                user=login("a1")
                assert "overtime" in state and "governance" in state
                entries=state["governance"]["entries"]
                assert any(item["module"]=="PERFORMANCE" for item in entries)
                ack=next(e for e in entries if e["module"]=="COMPLIANCE")
                if version=="current":
                    assert ack["state"]=="OPEN"
                    api("actions/gov.sign",manager,{"id":ack["id"]})
                    api("actions/gov.exam",manager,{"id":ack["id"],"answer":"B"})
                    api("actions/gov.toggle",manager,{"id":"team"})
                    req=act(user,"apply",sealId="A-DEPT",title="Demo",body="sample",mode="ELECTRONIC",count=1)
                    act(manager,"decide",id=req,decision="APPROVE")
                    assert api("workspace",user)["seal"]["requests"][0]["stage"]=="READY"
                    consumed=act(user,"apply",sealId="A-DEPT",title="Used",body="another sample",mode="ELECTRONIC",count=1)
                    act(manager,"decide",id=consumed,decision="APPROVE")
                    act(login("a2"),"execute",id=consumed)
                    # Abruptly kill the local test process as soon as the execution is acknowledged.
                else:
                    assert ack["state"]=="DONE" and state["governance"]["layout"]==["schedule"]
                    rows={row["id"]:row for row in api("workspace",user)["seal"]["requests"]}
                    assert set(rows)=={req,consumed}, "Missing committed seal requests after restart"
                    assert rows[consumed]["stage"]=="ARCHIVED" and not rows[consumed]["canCancel"]
                    after=rows[req]
                    assert after["id"]==req and after["stage"]=="EXPIRED" and after["canCancel"]
                    keeper=api("workspace",login("a2"))["seal"]["requests"]
                    assert len(keeper)==1 and keeper[0]["id"]==consumed and not keeper[0]["canExecute"]
                    act(user,"decide",id=req,decision="WITHDRAW")
                    events=api("seal/evidence",login("aud"),{"sealId":"A-DEPT"})["events"]
                    assert [e["eventCode"] for e in events]==["SEAL_SEEDED","APPLY","APPROVE","APPLY","APPROVE","EXECUTE","WITHDRAW"]
                print(version,"HTTP 200, four original tasks, three calendar entries, seal state verified")
            finally:
                if proc.poll() is None:
                    proc.terminate()
                proc.wait(timeout=20)
        print("Package contents, DB continuity, permit expiry and journal verification passed")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Assertions are required. Run without -O.")
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--pilot05", action="store_true", help="Check the 05 ZIP and SHA-256 instead of the local Gradle distribution")
    parser.add_argument("legacy", nargs="?", type=Path, help="Optional earlier ZIP to exercise upgrade before restart")
    args = parser.parse_args()
    if args.pilot05:
        check_digest(PILOT05)
    check(PILOT05 if args.pilot05 else ARCHIVE, args.legacy, args.pilot05)
