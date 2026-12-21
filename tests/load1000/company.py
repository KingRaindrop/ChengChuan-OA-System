"""Temporary company fixture for the packaged Windows pilot. No external targets."""
from pathlib import Path
import argparse,os,sys,tempfile,ctypes,signal,socket,subprocess,time,zipfile
from datetime import datetime,timedelta,timezone
import psutil
from verify import selected_package

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[1]
if not __debug__:
    sys.exit("Assertions are required. Run without -O.")
_parser=argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
_parser.add_argument("--pilot05", action="store_true", help="Use the 05 ZIP and SHA-256 instead of 04")
_parser.add_argument("--worker", action="store_true", help=argparse.SUPPRESS)
_options=_parser.parse_args()
BUNDLE,SHA=selected_package(_options.pilot05)
ZONE=timezone(timedelta(hours=8))
def now():
    return datetime.now(ZONE)
def day(n=0):
    return (now().date()+timedelta(days=n)).isoformat()

DEPT=["A","B"]+[f"T{i:02}" for i in range(2,20)]
MGR=["ma","mb"]+[f"m{i:02}" for i in range(2,20)]
EXTRA=[f"u{i:04}" for i in range(29,1001)]
WORKERS=["a1","a2","b2"]+EXTRA
SPECIAL=["aud","hr","finance","legal"]
REGULAR=WORKERS+MGR+["dir"]
PEOPLE=REGULAR+SPECIAL
DUAL={"a1":"b1",**{u:"v"+u[1:] for u in EXTRA[:49]}}
GROUP={"a1":0,"a2":0,"b1":1,"b2":1,**{s:i%20 for i,s in enumerate(EXTRA)}}
GROUP.update({s:(GROUP[u]+1)%20 for u,s in DUAL.items()})
MANAGER={s:MGR[g] for s,g in GROUP.items()}
TEAM=[[u for u in WORKERS if GROUP[u]==g] for g in range(20)]
assert len(set(PEOPLE))==1000 and len(DUAL)==50
def make_sql():
    yield "DELETE FROM oa_session"
    yield "INSERT INTO oa_dept VALUES "+",".join(f"('T{i:02}','模拟部门{i:02}','sh','e1')" for i in range(2,20))
    yield "INSERT INTO oa_person(id,emp_no,display_name) VALUES "+",".join(
        f"('s{i:04}','SIM{i:05}','仿真员工{i:04}')" for i in range(11,1001))
    into="INSERT INTO oa_assignment(id,person_id,dept_id,role_code,manager_id) VALUES "
    yield into+",".join(f"('{MGR[i]}','s{i+9:04}','{DEPT[i]}','MANAGER','dir')" for i in range(2,20))
    yield into+",".join(f"('{s}','s{s[1:]}','{DEPT[GROUP[s]]}','EMPLOYEE','{MANAGER[s]}')" for s in GROUP if s[0] in "uv")
    # Only this disposable fixture admits the simulated staff. Do not put them on the demo menu.
    yield "INSERT INTO oa_demo_assignment(assignment_id,person_id,emp_no,role_code,listed) SELECT a.id,p.id,p.emp_no,a.role_code,FALSE FROM oa_assignment a JOIN oa_person p ON p.id=a.person_id WHERE p.emp_no LIKE 'SIM%' AND p.id LIKE 's%'"
    yield "INSERT INTO time_account SELECT id FROM oa_person WHERE emp_no LIKE 'SIM%'"
    for code,valid,qty in [('short',30,720),('long',365,3840)]:
        yield f"INSERT INTO time_lot(id,person_id,valid_from,expires_on,granted_at,granted_minutes) SELECT concat('{code}',id),id,DATE '{day(-1)}',DATE '{day(valid)}',CURRENT_TIMESTAMP,{qty} FROM oa_person WHERE emp_no LIKE 'SIM%'"
    yield "INSERT INTO fin_budget(dept_id,limit_cents) SELECT id,CASE WHEN id='T19' THEN 100000 ELSE 50000000 END FROM oa_dept WHERE id LIKE 'T%'"
    yield "INSERT INTO ot_budget(dept_id,limit_min) SELECT id,60000 FROM oa_dept WHERE id LIKE 'T%'"
    yield "INSERT INTO fin_authority SELECT id,person_id,'MANAGER',999999,1000000 FROM oa_assignment WHERE role_code='MANAGER' AND person_id LIKE 's%'"
    yield "INSERT INTO gov_layout SELECT id,TRUE,TRUE FROM oa_assignment WHERE person_id LIKE 's%'"
    yield "INSERT INTO rec_grant(seat_id,person_id,emp_no,dept_id,role_code,entity_id,branch_id,clearance,may_create) SELECT a.id,a.person_id,p.emp_no,a.dept_id,a.role_code,'e1','sh',2,FALSE FROM oa_assignment a JOIN oa_person p ON p.id=a.person_id WHERE p.emp_no LIKE 'SIM%'"
    yield "INSERT INTO ot_profile(id,assignment_id,person_id,dept_id,role_code,country_code,region_code,zone_id,job_code,grade_code,work_system,effective_at) SELECT id,id,person_id,dept_id,role_code,'CN','SH','Asia/Shanghai',role_code,CASE WHEN role_code='MANAGER' THEN 'M1' ELSE 'P1' END,'STANDARD',TIMESTAMP '2020-01-01 00:00:00' FROM oa_assignment WHERE person_id LIKE 's%'"

class Host:
    def __init__(self,work):
        self.work=work
        self.proc=None
        self.log=work/"run.log"
        self.logfile=None
        with socket.socket() as s:
            s.bind(("127.0.0.1",0))
            self.port=s.getsockname()[1]
        with zipfile.ZipFile(BUNDLE) as z:
            assert z.testzip() is None and not any(".oa-data" in k for k in z.namelist())
            for i in z.infolist():
                if i.filename.startswith("oas-pilot/lib/") and i.filename.endswith(".jar"):
                    assert len(Path(i.filename).parts)==3
                    z.extract(i,work)
        (work/"fixture.test").touch()
        subprocess.run(["javac","-encoding","UTF-8","-d",str(work),str(HERE/"CompanyDb.java")],cwd=work,check=True)
        self.cp=os.pathsep.join([".","oas-pilot/lib/*"])
        self.application_cp="oas-pilot/lib/*"
        self.starts=[]
    def start(self):
        assert self.proc is None
        t=time.perf_counter()
        self.logfile=self.log.open("wb")
        env={k:v for k,v in os.environ.items() if not k.upper().startswith(("SPRING_","SERVER_","JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS"))}
        self.proc=subprocess.Popen(["java","-Xms512m","-Xmx3072m","-cp",self.application_cp,"com.group.oa.OaApplication","--server.address=127.0.0.1",f"--server.port={self.port}"],cwd=self.work,stdout=self.logfile,stderr=subprocess.STDOUT,env=env)
        for _ in range(1200):
            if self.proc.poll() is not None:
                raise RuntimeError(self.log.read_bytes()[-2000:])
            if b"Started OaApplication" in self.log.read_bytes()[-6000:]:
                break
            time.sleep(.1)
        else:
            raise RuntimeError("Startup failed")
        self.jvm=psutil.Process(self.proc.pid)
        assert {(s.laddr.ip,s.laddr.port) for s in self.jvm.net_connections('tcp') if s.status=='LISTEN'}=={("127.0.0.1",self.port)}
        self.starts.append(round(time.perf_counter()-t,3))
    def stop(self,crash=False):
        if self.proc is None:return
        p=self.proc
        try:
            if p.poll() is None:
                if crash:
                    p.kill()
                elif os.name=="nt":
                    console=(ctypes.c_uint * 32)()
                    n=ctypes.windll.kernel32.GetConsoleProcessList(console,32)
                    if not (n==2 and set(console[:n])=={os.getpid(),p.pid}):
                        raise RuntimeError("Private test console required")
                    if not ctypes.windll.kernel32.GenerateConsoleCtrlEvent(0,0):raise RuntimeError("Ctrl+C")
                else:p.send_signal(signal.SIGINT)
                p.wait(30)
            if not crash and b"Shutdown completed" not in self.log.read_bytes()[-6000:]:
                raise RuntimeError(("H2 shutdown not observed",self.log.read_bytes()[-1500:]))
        finally:
            if p.poll() is None:
                p.kill()
                p.wait(15)
            self.logfile.close()
            self.proc=None
    def db(self,checks=None):
        assert self.proc is None
        if checks is None:
            (self.work/"seed.sql").write_text("\n".join(make_sql()),encoding="utf8")
        else:
            (self.work/"checks.sql").write_text("\n".join(k+"\t"+v for k,v in checks.items()),encoding="utf8")
        output=subprocess.check_output(["java","-cp",self.cp,"CompanyDb","seed" if checks is None else "checks"],cwd=self.work)
        return {k:int(v) for k,v in [line.split("=") for line in output.decode().splitlines()]}
    def setup(self):
        self.start()
        # Spring's "Started" marker precedes ApplicationRunner which installs the base data.
        import http.client
        for _ in range(100):
            c=http.client.HTTPConnection("127.0.0.1",self.port,timeout=8)
            c.request("POST","/api/v1/demo/session",'{"assignmentId":"ma"}',{"Content-Type":"application/json"})
            r=c.getresponse()
            r.read()
            c.close()
            if r.status==200: break
            time.sleep(.15)
        else: raise RuntimeError("Seed not ready")
        self.stop()
        self.db()
        self.before=self.db({"persons":"SELECT count(distinct emp_no) FROM oa_person","seats":"SELECT count(*) FROM oa_assignment","dual":"SELECT count(*) FROM (SELECT person_id FROM oa_assignment GROUP BY person_id HAVING count(*)=2) x","managers":"SELECT count(*) FROM oa_assignment WHERE role_code='MANAGER'","accounts":"SELECT count(*) FROM time_account","initial_audits":"SELECT count(*) FROM oa_audit","commands":"SELECT count(*) FROM oa_command","employees":"SELECT count(distinct person_id) FROM oa_assignment WHERE role_code='EMPLOYEE'"})
        print("Initial fixture",self.before,flush=True)
        # HR has an extra account for overtime review, but cannot clock in.
        assert list(self.before.values())[:5]==[1000,1050,50,20,997]
        self.start()

def run(main,host_type=Host):
    if os.name=="nt" and not _options.worker:
        p=subprocess.Popen([sys.executable,"-X","utf8","-u",str(Path(sys.argv[0]).resolve()),"--worker",*sys.argv[1:]],creationflags=subprocess.CREATE_NO_WINDOW,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
        for line in p.stdout: print(line.decode("utf8",errors="replace").rstrip(),flush=True)
        sys.exit(p.wait())
    if os.name=="nt":
        if not ctypes.windll.kernel32.SetConsoleCtrlHandler(None,False):sys.exit("No test console")
        signal.signal(signal.SIGINT,lambda *_:None)
    print("PACKAGE",BUNDLE.name,SHA,flush=True)
    with tempfile.TemporaryDirectory(prefix="oa1000_") as tmp:
        host=host_type(Path(tmp))
        try:
            host.setup()
            main(host)
        finally:
            host.stop()

if __name__=="__main__":
    def check(host):
        import http.client,json
        c=http.client.HTTPConnection('127.0.0.1',host.port,timeout=25)
        for seat in ["u0029","m05","b1","dir","hr","aud"]:
            t=time.perf_counter()
            c.request("POST","/api/v1/demo/session",json.dumps({"assignmentId":seat}),{"Content-Type":"application/json"})
            token=json.loads(c.getresponse().read())["token"]
            c.request("GET","/api/v1/workspace",headers={"Authorization":"Bearer "+token})
            r=c.getresponse()
            data=r.read()
            actor=json.loads(data).get("actor",{}).get("assignmentId")
            print(seat,actor,round(time.perf_counter()-t,4),r.status,len(data))
            if actor!=seat:
                print(host.log.read_bytes()[-3500:])
                raise ValueError("Invalid fixture")
        c.close()
    run(check)
