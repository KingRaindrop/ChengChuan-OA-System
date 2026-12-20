from company import *
from meter import Job

def cal(u,tag):
    return Job(u,"calendar.add",dict(date=day(2),start="09:00",end="09:20",title=tag+"-"+u,place="Test"),"calendar-"+tag+"-"+u+"-2026")

def login(s):return Job(s,"login",dict(assignmentId=s))
def switch(u,dest):return Job(u,"switch",dict(assignmentId=dest))

def start(m):
    m.begin(1,"全员登录与首次工作台")
    who=PEOPLE[:]
    m.rng.shuffle(who)
    m.batch("session",[login(u) for u in who],48,50)
    if len(m.tokens)<1000:
        m.batch("missing_session",[login(u) for u in who if not m.tokens.get(u)],4)
    m.check("distinct_sessions",len(set(m.tokens.values())),1000)
    def home(u):
        if m.meta["variant"]=="isolated-asset-read-control" and u in WORKERS and GROUP[u]>=2:
            def no_inventory(obj):
                entries=obj["governance"]["entries"]
                return (any(e["module"]=="PORTAL" for e in entries)
                        and not any(e["module"]=="ASSET" for e in entries))
            return Job(u,test=no_inventory)
        return Job(u)
    m.batch("home",[home(u) for u in who],48,1000/30)
    if m.meta["variant"]=="isolated-asset-read-control":
        m.meta["control_sha256"]=m.host.control_sha
        unknown={m.actor[u] for u in WORKERS if GROUP[u]>=2}
        m.check("unmapped_no_inventory",sum(x["phase"]=="home" and x["pid"] in unknown and x["valid"] for x in m.data),874)
    m.end()

    m.begin(2,"上班打卡与网络重试")
    jobs=[Job(u,"time.punch",dict(direction="IN"),"clock-in-2026-"+u) for u in REGULAR]
    ids=m.batch("clock_in",jobs,100)
    m.check("in_ids",len(set(ids)-{None}),996)
    again=m.batch("clock_retry",jobs[:100]+[Job(u,"time.punch",dict(direction="IN")) for u in REGULAR[100:200]],48)
    m.check("same_punch_ids",sum(x is not None and x==y for x,y in zip(ids,again)),200)
    m.check("same_key_replays",m.phases[-1]["replay"],100)
    m.batch("other_roles",[Job(s) for s in SPECIAL])
    m.end()

    m.begin(3,"日程写入与双岗切换")
    ids=m.batch("calendar",[cal(s,"AM") for s in REGULAR],48,90)
    m.check("calendar_ids",len(set(ids)-{None}),996)
    m.batch("support_home",[Job(s) for s in SPECIAL])
    old=m.tokens.copy()
    m.batch("switch_in",[switch(u,b) for u,b in DUAL.items()])
    m.batch("old_session",[Job(u,previous=old[u],allow="401-SESSION_EXPIRED") for u in DUAL])
    def isolated(u):
        return lambda obj:all(e["title"]!="AM-"+u for e in obj["calendar"]["items"]) and obj["time"]["today"]["inAt"] is not None
    m.batch("seat_check",[Job(b,test=isolated(u)) for u,b in DUAL.items()],12)
    m.batch("switch_back",[switch(b,u) for u,b in DUAL.items()])
    m.batch("seat_return",[Job(u,test=lambda obj: any(e["title"]=="AM-"+obj["actor"]["assignmentId"] for e in obj["calendar"]["items"])) for u in DUAL],12)
    m.end()

    m.begin(4,"部门公文签发与集中回执")
    ids=m.batch("draft",[Job(s,"records.draft",dict(id="DRAFT-"+DEPT[i],level=1,title="TEST-"+DEPT[i],text="Review internal notice",targets=",".join(TEAM[i]),due=day(7))) for i,s in enumerate(MGR)],12)
    m.check("drafted",len(set(ids)-{None}),20)
    m.batch("issue",[Job("dir","records.issue",dict(id=i)) for i in ids],1)
    receipts=[Job(s,"records.receipt",dict(id=ids[GROUP[s]]),"acknowledge-"+s+"-2026") for s in WORKERS]
    m.batch("receipt",receipts,80)
    m.batch("receipt_retry",receipts[0:50],32)
    m.check("receipt_idempotency",m.phases[-1]["replay"],50)
    m.batch("desk",[Job(s) for s in SPECIAL])
    m.end()
