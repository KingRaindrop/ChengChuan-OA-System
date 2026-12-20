from company import *
from meter import Job

def start(m):
    m.begin(5,"请假冻结、双经理会签与退单")
    owners=list(DUAL)+EXTRA[100:170]
    leaves=[Job(u,"time.apply",dict(date=day(8),period="FULL")) for u in owners]
    ids=m.batch("leave",leaves,24)
    m.check("new_leave_ids",len(set(ids)-{None}),120)
    m.batch("leave_overlap",[Job(u,"time.apply",dict(date=day(8),period="AM"),allow="409-TIME_OVERLAP") for u in owners[:25]],16)
    def vote(u,d,i):
        return Job(u,"time.decide",dict(id=ids[i],decision=d))
    votes=[vote(MANAGER[u],"APPROVE" if i<100 else "REJECT",i) for i,u in enumerate(owners[:110])]
    m.batch("first_vote",votes,16)
    m.batch("partial_check",[Job(u,test=lambda o,i=i:any(t["id"]==ids[i] and t["progress"]=="1/2" and t["status"]=="PENDING" for t in o["tasks"])) for i,u in enumerate(DUAL)],12)
    m.batch("second_vote",[vote(MANAGER[DUAL[u]],"APPROVE",i) for i,u in enumerate(DUAL)],16)
    m.batch("withdraw",[vote(owners[i],"WITHDRAW",i) for i in range(110,120)],10)
    m.batch("co_worker",[Job(s) for s in PEOPLE if s not in owners],32,35)
    m.end()

    m.begin(6,"月末费用、采购与预算竞争")
    eligible=[u for u in EXTRA if GROUP[u]!=19]
    def expense(u,invoice,amount=10000):
        return Job(u,"finance.expense",dict(invoiceNo=invoice,title="Office fee",amountCents=amount))
    normal=eligible[:200]
    fees=m.batch("expense",[expense(u,"REG"+u) for u in normal],32)
    m.batch("pay_review",[Job(MANAGER[u],"finance.decide",dict(id=oid,decision="APPROVE" if i<180 else "REJECT")) for i,(u,oid) in enumerate(zip(normal,fees))],16)
    participants=eligible[200:250]
    race=[expense(u,"TICKET2026" if i%2 else "Ticket-2026") for i,u in enumerate(participants)]
    for j in race:j.allow="OK|409-INVOICE_TAKEN"
    m.batch("same_invoice",race,32)
    m.check("one_invoice",m.phases[-1]["ok"],1)
    m.check("invoice_refusals",m.phases[-1]["refused"],49)
    cap=[expense(s,"HOT"+s) for s in TEAM[19]]
    for j in cap:j.allow="OK|409-BUDGET_EXCEEDED"
    m.batch("budget_limit",cap,32)
    m.check("budget_10",m.phases[-1]["ok"],10)
    m.check("budget_refusals",m.phases[-1]["refused"],len(cap)-10)
    pr=eligible[300:340]
    orders=m.batch("purchase",[Job(u,"finance.purchase",dict(project="TEAM"+u,title="Equipment "+u,amountCents=60000)) for u in pr],20)
    m.batch("pr_review",[Job(MANAGER[u],"finance.decide",dict(id=oid,decision="APPROVE")) for u,oid in zip(pr,orders)],16)
    m.batch("month_home",[Job(s) for s in PEOPLE if s not in normal+participants+TEAM[19]+pr],28,35)
    m.end()

    m.begin(7,"IM、邮件、跨级与资料权限")
    def peer(u):
        team=TEAM[GROUP[u]]
        return team[(team.index(u)+1)%len(team)]
    sends=[]
    for i,u in enumerate(WORKERS):
        b={"channel":"IM","to":[peer(u)],"contents":"Internal update"}
        if i%2==0:b.update(channel="MAIL",subject="Department update")
        sends.append(Job(u,"collab.send",b))
    mids=m.batch("send",sends,40)
    m.check("message_count",len(set(mids)-{None}),975)
    m.batch("read",[Job(peer(u),"collab.read",dict(id=mid)) for u,mid in zip(WORKERS,mids)],32)
    m.batch("cc_denied",[Job(u,"collab.send",dict(channel="MAIL",to=[peer(u)],cc=["dir"],subject="CC",contents="Test"),allow="403-COMM_DENIED") for u in EXTRA[:50]],16)
    m.batch("bcc_denied",[Job(u,"collab.send",dict(channel="MAIL",to=[peer(u)],bcc=["dir"],subject="BCC",contents="Test"),allow="403-COMM_DENIED") for u in EXTRA[50:100]],16)
    m.batch("document_denied",[Job(u,"collab.preview",dict(id="guide-ma"),allow="403-DOC_DENIED") for u in EXTRA[:60] if GROUP[u]!=0],12)
    m.batch("second_workspace",[Job("b1","login",dict(assignmentId="b1"))])
    [source]=m.batch("internal_doc",[Job("ma","collab.send",dict(channel="MAIL",to=["a1","a2"],subject="Guide",contents="Preview",documentId="guide-ma"))])
    m.batch("forward_denied",[Job("b1","collab.send",dict(channel="MAIL",to=["b2"],sourceId=source),allow="403-COMM_DENIED")])
    m.batch("support",[Job(u) for u in MGR+["dir"]+SPECIAL],8)
    m.end()

    m.begin(8,"IT 与设施工单风暴、派单和验收")
    jobs=[Job(s,"collab.ticket",dict(site="SH-A03",category="VPN") if i<600 else dict(site="SH-B08",category="AC")) for i,s in enumerate(WORKERS)]
    tickets=m.batch("ticket",jobs,64)
    m.check("different_tickets",len(set(tickets)-{None}),975)
    m.batch("repeat_ticket",jobs[:50],16)
    handlers=m.batch("duty",[Job(s,keep=True) for s in ("mb","ma")],2)
    for data,s,cat,count in zip(handlers,["mb","ma"],["VPN","AC"],[600,375]):
        matches=[row for row in (data or {}).get("collab",{}).get("incidents",[]) if row["category"]==cat and row["site"]==("SH-A03" if s=="mb" else "SH-B08")]
        m.check("incident_"+cat,len(matches),1)
        if not matches:continue
        m.check("reports_"+cat,matches[0]["reports"],count)
        for state in ("PROCESSING","RESOLVED"):
            m.batch("status_"+cat+"_"+state,[Job(s,"collab.progress",dict(id=matches[0]["id"],state=state))])
    m.batch("confirm",[Job(u,"collab.confirm",dict(id=tid)) for u,tid in zip(WORKERS,tickets)],36)
    m.batch("others",[Job(s) for s in MGR[2:]+["dir"]+SPECIAL],10)
    m.end()

    m.begin(9,"晚高峰签退、门户与行政混合负载")
    actions=[Job(u,"time.punch",dict(direction="OUT")) for u in REGULAR]
    actions+=[Job(u) for u in EXTRA[:240]+MGR+SPECIAL]
    actions+=[Job(u,"gov.toggle",dict(id="team")) for u in EXTRA[240:440]]
    actions+=[Job(u,"collab.send",dict(channel="IM",to=[peer(u)],contents="Closing")) for u in EXTRA[440:540]]
    m.rng.shuffle(actions)
    m.batch("mixed",actions,64,80)
    m.end()
