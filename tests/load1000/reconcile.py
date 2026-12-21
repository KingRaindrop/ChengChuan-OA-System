"""Offline accounting for the single-use, synthetic database, including the two demo holds."""
from company import BUNDLE, day


def start(m):
    m.r=0
    m.phase="reconcile"
    m.host.stop()
    leave="leave_day=DATE '"+day(8)+"'"
    incidents="NOT i.p0 AND ((i.site='SH-A03' AND i.category='VPN') OR (i.site='SH-B08' AND i.category='AC'))"
    success="outcome='OK' AND event_type NOT IN ('demo.login','seat.switch')"
    # Every retryable action here has one successful acknowledgement of its original key,
    # possibly during recovery. Repeated business keys and repeated HTTP keys are distinct.
    acknowledged_keys=sum(r["status"]==200 and not r["replay"] and r["op"] not in {"view","login","switch"}
                          and r["phase"] not in {"acknowledged","kill_inflight","retry_after"} for r in m.data)+995
    tests={
        "clock_in": ("SELECT COUNT(*) FROM time_punch WHERE direction='IN'",996),
        "clock_out": ("SELECT COUNT(*) FROM time_punch WHERE direction='OUT'",996),
        "clock_pairs": ("SELECT COUNT(*) FROM (SELECT person_id,shift_day FROM time_punch GROUP BY person_id,shift_day HAVING COUNT(*)=2 AND COUNT(DISTINCT direction)=2) x",996),
        "am_schedule": ("SELECT COUNT(*) FROM schedule_item WHERE title LIKE 'AM-%'",996),
        "recovered_schedule": ("SELECT COUNT(*) FROM schedule_item WHERE title LIKE 'FAIL-%'",995),
        "recovered_people": ("SELECT COUNT(DISTINCT person_id) FROM schedule_item WHERE title LIKE 'FAIL-%'",995),
        "recovered_keys": ("SELECT COUNT(*) FROM oa_command WHERE retry_key LIKE 'calendar-FAIL-%'",995),
        "issued": ("SELECT COUNT(*) FROM rec_dispatch WHERE stage='ISSUED'",20),
        "received": ("SELECT COUNT(*) FROM rec_delivery WHERE received_at IS NOT NULL",975),
        "missing_receipts": ("SELECT COUNT(*) FROM rec_delivery WHERE received_at IS NULL",0),
        "leaves": (f"SELECT COUNT(*) FROM time_leave WHERE {leave}",120),
        "approved": (f"SELECT COUNT(*) FROM time_leave WHERE {leave} AND status='APPROVED'",100),
        "rejected": (f"SELECT COUNT(*) FROM time_leave WHERE {leave} AND status='REJECTED'",10),
        "withdrawn": (f"SELECT COUNT(*) FROM time_leave WHERE {leave} AND status='WITHDRAWN'",10),
        "signatures": (f"SELECT COUNT(*) FROM time_sign s JOIN time_leave l ON l.id=s.leave_id WHERE {leave}",170),
        "dual_approval": (f"SELECT COUNT(*) FROM (SELECT s.leave_id FROM time_sign s JOIN time_leave l ON l.id=s.leave_id WHERE {leave} AND l.status='APPROVED' AND s.decision='APPROVE' GROUP BY s.leave_id HAVING COUNT(DISTINCT s.manager_person)=2) x",50),
        "used_minutes": ("SELECT SUM(used_minutes) FROM time_lot",48000),
        "held_minutes": ("SELECT SUM(held_minutes) FROM time_lot",660),
        "quota_overdrawn": ("SELECT COUNT(*) FROM time_lot WHERE held_minutes+used_minutes>granted_minutes OR held_minutes<0 OR used_minutes<0",0),
        "lot_imbalance": ("""SELECT COUNT(*) FROM time_lot b LEFT JOIN (
             SELECT a.lot_id,SUM(CASE WHEN l.status='APPROVED' THEN a.minutes ELSE 0 END) AS spent,
             SUM(CASE WHEN l.status='PENDING' THEN a.minutes ELSE 0 END) AS reserved FROM time_allocation a
             JOIN time_leave l ON l.id=a.leave_id GROUP BY a.lot_id) t ON t.lot_id=b.id
             WHERE b.held_minutes<>COALESCE(t.reserved,0) OR b.used_minutes<>COALESCE(t.spent,0)""",0),
        "requests": ("SELECT COUNT(*) FROM fin_request",253),
        "invoice": ("SELECT COUNT(*) FROM fin_invoice WHERE invoice_key='TICKET2026'",1),
        "expense_approved": ("SELECT COUNT(*) FROM fin_request WHERE status='APPROVED' AND kind='EXPENSE'",180),
        "purchase_approved": ("SELECT COUNT(*) FROM fin_request WHERE status='APPROVED' AND kind='PURCHASE'",40),
        "spent_cents": ("SELECT SUM(used_cents) FROM fin_budget",1800000),
        "held_cents": ("SELECT SUM(held_cents) FROM fin_budget",2906650),
        "hot_held_cents": ("SELECT held_cents FROM fin_budget WHERE dept_id='T19'",100000),
        "budget_overdrawn": ("SELECT COUNT(*) FROM fin_budget WHERE used_cents+held_cents>limit_cents OR used_cents<0 OR held_cents<0",0),
        "budget_imbalance": ("""SELECT COUNT(*) FROM fin_budget b LEFT JOIN (
             SELECT dept_id, SUM(CASE WHEN status='PENDING' OR (status='APPROVED' AND kind='PURCHASE') THEN amount_cents ELSE 0 END) AS reserved,
             SUM(CASE WHEN status='APPROVED' AND kind='EXPENSE' THEN amount_cents ELSE 0 END) AS spent
             FROM fin_request GROUP BY dept_id) x ON x.dept_id=b.dept_id
             WHERE b.held_cents<>COALESCE(x.reserved,0) OR b.used_cents<>COALESCE(x.spent,0)""",0),
        "journal_entries": ("SELECT COUNT(*) FROM fin_entry",493),
        "journal_errors": ("""SELECT COUNT(*) FROM fin_entry e JOIN fin_request f ON f.id=e.request_id
             WHERE f.amount_cents<>e.amount_cents OR (action_code<>'HOLD' AND action_code<>CASE
             WHEN f.status='REJECTED' THEN 'RELEASE' WHEN f.status='PENDING' THEN 'NONE'
             WHEN f.kind='PURCHASE' THEN 'COMMITMENT' ELSE 'USE' END)""",0),
        "messages_read": ("SELECT COUNT(*) FROM collab_delivery WHERE read_at IS NOT NULL",975),
        "messages_added": ("SELECT COUNT(*) FROM collab_message WHERE id NOT IN ('mail-guide','im-sync')",1076),
        "unwanted_recipients": ("SELECT COUNT(*) FROM collab_delivery WHERE recipient='dir' OR delivery_type='BCC'",0),
        "forwards": ("SELECT COUNT(*) FROM collab_message WHERE source_id IS NOT NULL",0),
        "incidents": (f"SELECT COUNT(*) FROM collab_incident i WHERE {incidents} AND i.state='RESOLVED'",2),
        "tickets": (f"SELECT COUNT(*) FROM collab_ticket t JOIN collab_incident i ON t.incident_id=i.id WHERE {incidents}",975),
        "tickets_confirmed": (f"SELECT COUNT(*) FROM collab_ticket t JOIN collab_incident i ON t.incident_id=i.id WHERE {incidents} AND t.confirmed_at IS NOT NULL",975),
        "layout_changes": ("SELECT COUNT(*) FROM gov_layout WHERE NOT team",200),
        "active_after": ("SELECT COUNT(*) FROM oa_person WHERE active",999),
        "disabled_seats": ("SELECT COUNT(*) FROM oa_assignment WHERE NOT active AND person_id='p1'",2),
        "revoked": ("SELECT COUNT(*) FROM oa_session WHERE person_id='p1'",0),
        "asset_recall": ("SELECT COUNT(*) FROM people_asset WHERE person_id='p1' AND state='RETURNING'",1),
        "exit_blocked": ("SELECT COUNT(*) FROM people_exit WHERE id='EXIT-P1' AND frozen_at IS NOT NULL AND ready_at IS NULL",1),
        "commands": ("SELECT COUNT(*) FROM oa_command",acknowledged_keys),
        "success_events": (f"SELECT COUNT(*) FROM oa_audit WHERE {success}",acknowledged_keys),
        "outbox": ("SELECT COUNT(*) FROM oa_outbox",acknowledged_keys),
        "missing_outbox": (f"SELECT COUNT(*) FROM oa_audit a LEFT JOIN oa_outbox o ON a.event_id=o.id WHERE {success} AND o.id IS NULL",0),
        "orphan_outbox": ("SELECT COUNT(*) FROM oa_outbox o LEFT JOIN oa_audit a ON a.event_id=o.id WHERE a.event_id IS NULL OR a.outcome<>'OK'",0),
        "replay_audit": ("SELECT COUNT(*) FROM oa_audit WHERE outcome='REPLAY'",sum(r["replay"] for r in m.data)),
        "refusal_audit": ("SELECT COUNT(*) FROM oa_audit WHERE outcome NOT IN ('REPLAY','OK')",sum(400<=r["status"]<500 for r in m.data)),
        "workspace_forbidden": ("SELECT COUNT(*) FROM oa_audit WHERE outcome='FORBIDDEN' AND event_type='workspace.read'",sum(r["op"]=="view" and r["code"]=="FORBIDDEN" for r in m.data)),
    }
    if BUNDLE.name == "oas-pilot-05.zip":
        tests.update({
            "server_diagnostics": ("SELECT COUNT(*) FROM oa_diagnostic WHERE source='SERVER'",
                                   sum(400<=r["status"]<500 for r in m.data)),
            "uncorrelated_diagnostics": ("""SELECT COUNT(*) FROM oa_diagnostic d LEFT JOIN oa_audit a
                ON a.request_id=d.request_id AND a.outcome=d.code WHERE a.event_id IS NULL""",0),
            "unsolicited_tickets": ("SELECT COUNT(*) FROM collab_incident WHERE category='DIAGNOSTIC'",0),
        })
    counts=m.host.db({k:" ".join(sql.split()) for k,(sql,_) in tests.items()})
    for k,(_,expected) in tests.items():
        m.check(k,counts[k],expected)
    m.summary["db"]=counts
    m.save()
    print("Offline database checks",len(tests),"failed",sum(not c["passed"] for c in m.checks if c["round"]==0),flush=True)
