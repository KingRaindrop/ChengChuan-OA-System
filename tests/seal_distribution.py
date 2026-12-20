"""Check the packaged distribution, optional earlier distribution, and restart safety locally."""
from pathlib import Path
import io
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
import uuid
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ARCHIVE = ROOT / "server/build/distributions/oas-pilot.zip"


def check():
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
            with urllib.request.urlopen(req,timeout=6) as r:
                return json.load(r)
        def login(seat):
            return api("demo/session",body={"assignmentId":seat})["token"]
        def act(token, action, **payload):
            return api("actions/seal."+action,token,payload)["result"]["id"]

        # Use an isolated persistent H2 directory for all three processes.
        versions = [("current",ARCHIVE),("restart",ARCHIVE)]
        if len(sys.argv)>1:
            versions.insert(0,("legacy",Path(sys.argv[1])))
        ids = None
        for version,path in versions:
            with zipfile.ZipFile(path) as bundle:
                assert bundle.testzip() is None
                for entry in bundle.namelist():
                    assert ".oa-data" not in entry and ".mv.db" not in entry
                    assert not Path(entry).is_absolute() and ".." not in Path(entry).parts
                for item in ["Start-OA.cmd","README.md","lib/oas-pilot.jar"]:
                    assert "oas-pilot/"+item in bundle.namelist()
                if version != "legacy":
                    assert bundle.read("oas-pilot/README.md")== (ROOT/"server/src/dist/README.md").read_bytes()
                    with zipfile.ZipFile(io.BytesIO(bundle.read("oas-pilot/lib/oas-pilot.jar"))) as jar:
                        for script in ["seal.sql","seal-monitor.sql","seal-registry.sql","seal-journal.sql","overtime.sql","overtime-ledger.sql","overtime-policy.sql",
                                       "people.sql","records.sql","governance.sql"]:
                            assert jar.read(script)==(ROOT/"server/src/main/resources"/script).read_bytes()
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
                with urllib.request.urlopen(base+"/",timeout=6) as index:
                    assert index.status==200
                initial=[q["id"] for q in state["tasks"] if q["kind"]!="SEAL"]
                assert len(initial)==4 and len(state["calendar"]["items"])==3
                if ids is None:
                    ids=initial
                assert ids==initial
                if version=="legacy":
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
    check()
