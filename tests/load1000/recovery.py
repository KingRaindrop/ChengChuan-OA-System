"""Exercise local account freeze, an ungraceful exit, then idempotent recovery."""
from time import perf_counter as clock
from company import REGULAR, SPECIAL
from first import cal
from meter import Job


def start(m):
    m.begin(10, "双岗冻结、进程中断与原键恢复")
    m.batch("live_before", [Job(u) for u in ("a1","b1")], 2)
    m.batch("freeze", [Job("hr","people.freeze",dict(id="EXIT-P1",empNo="SH01351"))], 1)
    revoked=[Job(u,allow="401-SESSION_EXPIRED") for u in ("a1","b1")]
    m.batch("frozen_session", revoked, 2)
    m.batch("frozen_login", [Job(u,"login",dict(assignmentId=u),allow="403-FORBIDDEN") for u in ("a1","b1")], 2)
    m.batch("premature_clear", [Job("hr","people.clear",dict(id="EXIT-P1"),allow="409-CONFLICT")], 1)
    jobs=[cal(u,"FAIL") for u in REGULAR if u!="a1"]
    confirmed=m.batch("acknowledged", jobs[:-48], 40)
    inflight=m.batch("kill_inflight", jobs[-48:], 48, crash=True)
    cut=m.killtime
    prior=confirmed+inflight
    m.meta["confirmed_before_restart"]=sum(v is not None for v in prior)
    m.check("interrupted_requests",m.phases[-1]["injected"]>0)
    m.save()
    m.host.start()
    m.batch("probe", [Job("aud")], 1)
    if m.data[-1]["status"]==200 and m.data[-1]["valid"]:
        m.meta["recover_s"]=round(clock()-cut,3)
    after=m.batch("retry_after", jobs, 32)
    m.meta["retry_done_s"]=round(clock()-cut,3)
    m.check("recovered_unique_cal",len(set(after)-{None}),995)
    m.check("changed_or_lost_ids",sum(a is not None and a!=b for a,b in zip(prior,after)),0)
    m.check("lost_replay_flags",sum(a is not None and not row["replay"] for a,row in zip(prior,m.data[-len(jobs):])),0)
    m.batch("frozen_after", revoked, 2)
    m.batch("roles", [Job(s) for s in SPECIAL])
    m.end()
