"""Bounded local HTTP client. CSV intentionally excludes tokens, payloads and employee data."""
import os, json, csv, threading, http.client, math, random, time, socket, sys, platform
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
from time import perf_counter as clock
from pathlib import Path
from dataclasses import dataclass
from company import ROOT, SHA, now, PEOPLE, DUAL, ZONE
import psutil
import subprocess
@dataclass
class Job:
    seat:str
    op:str="view"
    body:dict=None
    key:str=""
    allow:str="OK"
    previous:str=""
    test:object=None
    keep:bool=False

def pct(seq,q):
    if not seq:return 0
    return round(sorted(seq)[math.ceil(len(seq)*q/100)-1],2)

def aggregate(rows):
    n=len(rows)
    if not n:return {}
    elapsed=max(.0001,max(r["end"] for r in rows)-min(r["start"] for r in rows))
    t=[r["ms"] for r in rows]
    return dict(n=n,actors=len(set(r['pid'] for r in rows)),seconds=round(elapsed,3),
        rps=round(n/elapsed,2),ok=sum(r["status"]==200 for r in rows),
        refused=sum(r["valid"] and 400<=r["status"]<500 for r in rows),
        injected=sum(r["fault"] for r in rows),unexpected=sum(not r["valid"] for r in rows),
        replay=sum(r["replay"] for r in rows),p50=pct(t,50),p95=pct(t,95),
        p99=pct(t,99),worst=max(t),queue_p99=pct([r["wait_ms"] for r in rows],99),
        e2e_p99=pct([r["wait_ms"]+r["ms"] for r in rows],99),
        bytes=sum(r["bytes"] for r in rows),codes=dict(Counter(r['code'] for r in rows)))

class Meter:
    def __init__(self,h):
        self.host=h
        self.out=ROOT/"output"/"simulation-1000"/now().strftime("%Y%m%d-%H%M%S")
        self.out.mkdir(parents=True)
        print("RESULTS",self.out,flush=True)
        self.zero=clock()
        self.local=threading.local()
        self.lock=threading.Lock()
        self.actor={v:i for i,v in enumerate(PEOPLE,1)}
        for a,b in DUAL.items():self.actor[b]=self.actor[a]
        self.tokens={}
        self.rng=random.Random(20261220)
        self.data=[]
        self.checks=[]
        self.meta=dict(started=now().isoformat(timespec="seconds"),runtime=platform.system()+" "+platform.release(),
            cpu_count=psutil.cpu_count(),ram_gib=round(psutil.virtual_memory().total/2**30,1),
            java=subprocess.getoutput("java -version").splitlines()[0],python=platform.python_version(),
            fixture=h.before,heap_mib=3072,db_connections=12,sha256=SHA,
            variant=getattr(h,"variant","packaged"),seed=20261220,psutil=psutil.__version__)
        self.summary=dict(meta=self.meta,rounds=[],checks=self.checks)
        self.phase=''
        self.r=0
        self.stop=threading.Event()
        self.samples=[]
        self.t=threading.Thread(target=self.sample,daemon=True)
        self.t.start()
    def sample(self):
        last=None
        while not self.stop.wait(.5):
            try:
                j=self.host.jvm
                if j!=last:
                    j.cpu_percent(None)
                    last=j
                else:
                    self.samples.append(dict(t=round(clock()-self.zero,3),round=self.r,phase=self.phase,
                       rss_mib=round(j.memory_info().rss/2**20,1),jvm_cpu_pct=round(j.cpu_percent(None)/psutil.cpu_count(),2),host_cpu_pct=psutil.cpu_percent(),threads=j.num_threads()))
            except (psutil.Error,AttributeError):pass
    def check(self,name,value,expect=True):
        entry=dict(round=self.r,name=name,observed=value,expected=expect,passed=value==expect)
        if not entry["passed"]:print("CHECK FAILED",entry,flush=True)
        self.checks.append(entry)
    def begin(self,n,title):
        self.r=n
        self.beg=len(self.data)
        self.phase=""
        self.title=title
        self.began=clock()
        self.phases=[]
        print(f"R{n:02} {title}",flush=True)
    def writecsv(self,name,rows):
        if not rows:return
        with (self.out/(name+".csv")).open("w",newline="",encoding="utf-8-sig") as f:
            w=csv.DictWriter(f,fieldnames=list(rows[0]))
            w.writeheader()
            w.writerows(rows)
    def save(self):
        self.summary["meta"]["start_seconds"]=self.host.starts
        (self.out/"results.json").write_text(json.dumps(self.summary,ensure_ascii=False,indent=2),encoding="utf8")
        self.writecsv("requests",self.data)
        self.writecsv("resources",self.samples[:])
        self.writecsv("checks",self.checks)
    def end(self):
        agg=aggregate(self.data[self.beg:])
        self.check("active_people",agg["actors"],1000)
        agg["wall_s"]=round(clock()-self.began,3)
        agg["peak_rss_mib"]=max((i["rss_mib"] for i in self.samples if i["round"]==self.r),default=0)
        self.summary["rounds"].append(dict(round=self.r,title=self.title,total=agg,phases=self.phases))
        print("ROUND",self.r,agg,flush=True)
        self.save()
    def done(self):
        self.stop.set()
        self.t.join()
        self.summary["meta"]["ended"]=now().isoformat(timespec="seconds")
        self.summary["meta"]["complete"]=len(self.summary["rounds"])==10 and bool(self.summary.get("db"))
        self.save()

    def send(self,job,release,seq):
        op,seat=job.op,job.seat
        c=getattr(self.local,"conn",None)
        if c is None:
            c=self.local.conn=http.client.HTTPConnection("127.0.0.1",self.host.port,timeout=20)
        route={"view":"workspace","login":"demo/session","switch":"session/switch"}.get(op,"actions/"+op)
        key=job.key or f"sim-{self.r:02}-{self.phase}-{seq:05}"
        hdr={"Content-Type":"application/json","Idempotency-Key":key}
        if op!="login":hdr["Authorization"]="Bearer "+(job.previous or self.tokens.get(seat,""))
        content=json.dumps(job.body,separators=(',',':')).encode() if job.body is not None else None
        ts=clock()
        with self.lock:
            self.live+=1
            self.peak=max(self.peak,self.live)
        replay=0
        status=0
        size=0
        result=None
        valid=False
        code="NO_RESPONSE"
        rid=""
        sent=None
        try:
            if self.phase=="kill_inflight":
                # Open every socket before the timed burst. Thread creation can otherwise
                # take longer than the entire batch on a fast machine.
                c.connect()
                self.ready.wait(timeout=15)
            c.request("GET" if op=="view" else "POST","/api/v1/"+route,content,hdr)
            if self.phase=="kill_inflight":
                sent=clock()
                with self.lock:
                    self.sent+=1
                    if self.sent>=self.trigger_count:self.trigger.set()
            r=c.getresponse()
            raw=r.read()
            end=clock()
            size=len(raw)
            status=r.status
            rid=r.getheader("X-Request-Id","")
            obj=json.loads(raw)
            code=obj.get("code","OK" if status==200 else "HTTP"+str(status))
            if status==200:
                valid=("OK" in job.allow.split("|")) and bool(rid)
                if op=="view":
                    valid=valid and obj.get("actor",{}).get("assignmentId")==seat
                    if seat not in {"aud","hr","legal","finance"}:
                        valid=valid and "time" in obj and "collab" in obj
                    if job.test:valid=valid and job.test(obj)
                    result=obj if job.keep else True
                elif op in ("login","switch"):
                    dest=job.body["assignmentId"]
                    value=obj.get("token")
                    if value:self.tokens[dest]=value
                    valid=valid and bool(value) and obj.get("requestId")==rid
                    result=bool(value)
                else:
                    result=obj.get("result",{}).get("id")
                    replay=int(obj.get("replayed",False))
                    valid=valid and obj.get("ok") is True and bool(result) and obj.get("requestId")==rid
            else:
                valid=(str(status)+"-"+code in job.allow.split("|")) and bool(rid)
        except (OSError,http.client.HTTPException,ValueError,KeyError,TypeError) as ex:
            end=clock()
            code=type(ex).__name__
            c.close()
            valid=False
        finally:
            with self.lock:self.live-=1
        fault=bool(self.phase=="kill_inflight" and status==0 and self.killtime and end>=self.killtime)
        if fault and sent is not None and sent<=self.killtime:
            with self.lock:self.interrupted_after_send+=1
        row=dict(round=self.r,phase=self.phase,seq=seq,pid=self.actor[seat],op=op,
            start=round(ts-self.zero,6),end=round(end-self.zero,6),ms=round((end-ts)*1000,3),
            wait_ms=round(max(0,ts-release)*1000,3),status=status,code=code,replay=replay,
            fault=int(fault),valid=int(bool(valid or fault)),bytes=size,request_id=rid)
        return row,result
    def batch(self,label,jobs,limit=32,rate=0,crash=False):
        jobs=list(jobs)
        if not jobs:return []
        self.phase=label
        self.live=self.peak=0
        self.killtime=0
        if crash:
            if label!="kill_inflight" or len(jobs)>limit:
                raise ValueError("An isolated crash batch needs one worker per request")
            self.ready=threading.Barrier(len(jobs)+1)
            self.trigger=threading.Event()
            self.trigger_count=max(1,len(jobs)//2)
            self.sent=self.interrupted_after_send=0
        start=clock()
        with ThreadPoolExecutor(min(len(jobs),limit)) as pool:
            # Time-based arrivals never wait for responses. For closed-loop work
            # each free worker pulls the next item, backlog latency reported separately.
            def call(n,j,due):
                if rate:
                    left=due-clock()
                    if left>0:time.sleep(left)
                return self.send(j,due,n)
            futs=[pool.submit(call,i,j,start+(i/rate if rate else 0)) for i,j in enumerate(jobs)]
            if crash:
                self.ready.wait(timeout=15)
                if not self.trigger.wait(timeout=5):
                    raise RuntimeError("Crash test never reached the minimum sent requests")
                self.killtime=clock()
                self.meta["outage_start"]=round(self.killtime-self.zero,6)
                self.meta["inflight_at_signal"]=self.live
                self.meta["sent_at_signal"]=self.sent
                self.host.stop(crash=True)
            out=[f.result() for f in futs]
        if crash:
            self.meta["interrupted_after_send"]=self.interrupted_after_send
            self.check("sent_without_response_at_restart",self.interrupted_after_send>0)
        rows=[r for r,v in out]
        self.data.extend(rows)
        a=aggregate(rows)
        a.update(label=label,limit=limit,peak=self.peak,rate=rate)
        self.phases.append(a)
        print(f'  {label}: n={len(rows)} peak={self.peak} seconds={a["seconds"]} p99={a["p99"]}ms codes={a["codes"]} unexpected={a["unexpected"]}',flush=True)
        return [v for r,v in out]
    def mix(self,label,jobs,limit=36,rate=0):
        jobs=list(jobs)
        seen={self.actor[j.seat] for j in jobs}
        jobs.extend(Job(s) for s in PEOPLE if self.actor[s] not in seen)
        self.rng.shuffle(jobs)
        return self.batch(label,jobs,limit,rate)
