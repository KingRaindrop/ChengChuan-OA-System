package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/** Pilot postings participate in the same transaction as time_account, the command and its audit. */
@Service
public class OvertimeLedger {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ENTITY = "e1";
    private final JdbcTemplate db;
    private final Clock clock;
    private final OvertimeRules rules;

    public OvertimeLedger(JdbcTemplate db, Clock clock, OvertimeRules rules) {
        this.db = db;
        this.clock = clock;
        this.rules = rules;
    }

    private LocalDate today() { return LocalDate.now(clock.withZone(ZONE)); }

    void seed() {
        db.update("INSERT INTO oa_dept VALUES('HR','人力资源部','sh','e1')");
        db.update("INSERT INTO oa_person(id,emp_no,display_name) VALUES('p8','SH01358','顾安')");
        db.update("INSERT INTO oa_assignment(id,person_id,dept_id,role_code) VALUES('hr','p8','HR','HR')");
        db.update("INSERT INTO time_account(person_id) VALUES('p8')");
        db.update("INSERT INTO ot_reviewer VALUES('hr','p8','SH01358','e1','sh','HR')");
        db.update("INSERT INTO ot_period VALUES (?,?, 'dir','p4','SH01354')", ENTITY, YearMonth.from(today()).toString());
        db.update("INSERT INTO ot_budget(dept_id,limit_min) VALUES ('A',60000),('B',60000)");
        // Two synthetic incident responses, including one early exit. Never grant overtime just for a ticket.
        for (var seat : List.of("a1","b1")) {
            for (int days = 1; days <= 2; days++) {
                String id = "P0-" + seat + "-" + days;
                Instant start = today().minusDays(days).atTime(19,0).atZone(ZONE).toInstant();
                Instant end = start.plus(Duration.ofHours(days==1 ? 3 : 2));
                db.update("""
                    INSERT INTO collab_incident(id,site,category,state,created_at,updated_at,p0)
                    VALUES (?,?,'VPN','RESOLVED',?,?,TRUE)
                    """, id, seat.equals("a1") ? "SH-A03" : "SH-B08", start, end);
                db.update("INSERT INTO collab_ticket VALUES (?,?,?,?,?)", "SR-"+id,id,seat,start,end);
                db.update("INSERT INTO ot_response VALUES (?,?,'p1',?,?)", id,seat,start,end);
                db.update("""
                    INSERT INTO ot_site_evidence(id,person_id,assignment_id,source_id,start_at,end_at)
                    VALUES (?,'p1',?,?,?,?)
                    """, "EV-"+id,seat,id,start,days==1 ? end : end.minusSeconds(1800));
            }
        }
    }

    private record Response(String id, Instant start, Instant end) {}
    private List<Response> responses(Actor me) {
        return db.query("""
            SELECT r.incident_id,r.start_at,r.end_at FROM ot_response r
            JOIN collab_incident i ON i.id=r.incident_id
            JOIN oa_assignment a ON a.id=r.assignment_id AND a.person_id=r.person_id AND a.active
            WHERE r.person_id=? AND r.assignment_id=? AND a.dept_id=? AND i.p0 AND i.category IN ('OA','VPN')
              AND i.state='RESOLVED' AND r.start_at>=i.created_at AND r.end_at<=i.updated_at
              AND r.end_at<=? AND r.end_at>=? ORDER BY r.end_at DESC, r.incident_id
            """, (rs,n)->new Response(rs.getString(1),rs.getTimestamp(2).toInstant(),rs.getTimestamp(3).toInstant()),
            me.personId(),me.assignmentId(),me.deptId(),clock.instant(),clock.instant().minus(Duration.ofHours(72)));
    }
    public List<Map<String,String>> sources(Actor me) {
        return responses(me).stream().map(r->Map.of("id",r.id(),"label",r.id()+" · VPN",
            "start",r.start().toString(),"end",r.end().toString())).toList();
    }
    public void requireSource(Actor me,String id,Instant start,Instant end) {
        if (responses(me).stream().noneMatch(r -> r.id().equals(id) && !start.isBefore(r.start()) &&
                !end.isAfter(r.end()) && start.isBefore(end))) throw new ApiError(409,"OT_SOURCE");
    }

    public int compMinutes(String person) {
        return db.queryForObject("""
            SELECT COALESCE(SUM(granted_minutes-held_minutes-used_minutes),0)
            FROM time_lot WHERE person_id=? AND lot_kind='COMP'
              AND valid_from<=? AND (expires_on IS NULL OR expires_on>=?)
            """, Integer.class,person,today(),today());
    }
    public String period(String id) {
        return db.queryForList("SELECT pay_month FROM ot_post WHERE request_id=?", String.class,id)
            .stream().findFirst().orElse(null);
    }

    public void hold(String id,String dept,int minutes) {
        if (minutes<=0 || db.update("""
            UPDATE ot_budget SET held_min=held_min+? WHERE dept_id=?
            AND limit_min-used_min-held_min>=?
            """,minutes,dept,minutes)!=1) throw new ApiError(409,"OT_BUDGET");
        db.update("INSERT INTO ot_cost(request_id,dept_id,reserved,status) VALUES (?,?,?,'HELD')",id,dept,minutes);
    }
    public void release(String id) { finishHold(id,0,null); }
    private record Hold(String dept,int minutes) {}
    private void finishHold(String id,int minutes,String dept) {
        Hold h=db.query("""
            SELECT dept_id,reserved FROM ot_cost WHERE request_id=? AND status='HELD' FOR UPDATE
            """,(rs,n)->new Hold(rs.getString(1),rs.getInt(2)),id).stream().findFirst()
            .orElseThrow(()->new ApiError(409,"OT_BUDGET"));
        if (minutes<0 || minutes>h.minutes() || (dept!=null && !h.dept().equals(dept)) ||
            db.update("""
                UPDATE ot_budget SET held_min=held_min-?,used_min=used_min+?
                WHERE dept_id=? AND held_min>=?
                """,h.minutes(),minutes,h.dept(),h.minutes())!=1) throw new ApiError(409,"OT_BUDGET");
        db.update("UPDATE ot_cost SET posted=?,status=? WHERE request_id=?",
            minutes,minutes==0 ? "RELEASED":"POSTED",id);
    }

    private YearMonth periodGate(boolean lock) {
        return YearMonth.parse(db.queryForObject("SELECT open_month FROM ot_period WHERE entity_id=?"+
            (lock ? " FOR UPDATE":""),String.class,ENTITY));
    }
    public String openPeriod() {return periodGate(false).toString();}
    private boolean operator(Actor a) {
        return a.role().equals("DIRECTOR") && db.queryForObject("""
            SELECT COUNT(*) FROM ot_period p JOIN oa_assignment a ON a.id=p.seat_id AND a.person_id=p.person_id
            JOIN oa_person u ON u.id=a.person_id AND u.active AND u.emp_no=p.emp_no
            JOIN oa_dept d ON d.id=a.dept_id AND d.entity_id=p.entity_id
            WHERE p.entity_id=? AND a.active AND a.role_code='DIRECTOR' AND a.dept_id=?
              AND a.id=? AND a.person_id=? AND u.emp_no=?
            """,Integer.class,ENTITY,a.deptId(),a.assignmentId(),a.personId(),a.empNo())==1;
    }
    public boolean canClose(Actor a) {return operator(a) && !periodGate(false).isAfter(YearMonth.from(today()));}

    @Transactional(propagation=Propagation.MANDATORY)
    public Object close(Actor actor,JsonNode body) {
        if (!operator(actor)) throw new ApiError(403,"FORBIDDEN");
        if (body.size()!=1) throw new ApiError(400,"INVALID_INPUT");
        String period=Inputs.text(body,"period",7);
        YearMonth gate=periodGate(true);
        if (!gate.toString().equals(period) || gate.isAfter(YearMonth.from(today()))) throw new ApiError(409,"OT_CLOSED");
        db.update("""
            INSERT INTO ot_close(entity_id,pay_month,closed_at,closed_by,post_count,pay_minutes,comp_minutes)
            SELECT ?,?,?,?,COUNT(*),COALESCE(SUM(CASE WHEN destination='PAY' THEN minutes ELSE 0 END),0),
                   COALESCE(SUM(CASE WHEN destination='COMP' THEN minutes ELSE 0 END),0)
            FROM ot_post WHERE pay_month=?
            """,ENTITY,period,clock.instant(),actor.assignmentId(),period);
        db.update("UPDATE ot_period SET open_month=? WHERE entity_id=?",gate.plusMonths(1).toString(),ENTITY);
        return Map.of("id",period);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void settle(String id,Actor worker,String destination,int minutes) {
        boolean comp="COMP".equals(destination);
        if ((!comp && !"PAY".equals(destination)) || minutes<=0) throw new ApiError(409,"OT_DESTINATION");
        // The caller locks the natural person and request. CAS also binds authority, owner and amount.
        if (db.update("""
            UPDATE ot_request SET stage=? WHERE id=? AND stage='READY' AND entity_id=?
              AND person_id=? AND assignment_id=? AND emp_no=? AND dept_id=? AND verified_minutes=?
              AND ((?='COMP' AND can_comp) OR (?='PAY' AND can_pay))
            """,destination,id,ENTITY,worker.personId(),worker.assignmentId(),worker.empNo(),worker.deptId(),
            minutes,destination,destination)!=1) throw new ApiError(409,"OT_DESTINATION");
        var parts=rules.parts(id).stream().filter(p->p.minutes()>0).toList();
        if (parts.stream().mapToInt(OvertimeRules.Part::minutes).sum()!=minutes) throw new ApiError(409,"OT_EVIDENCE");
        YearMonth work=parts.stream().map(p->YearMonth.from(p.day())).max(Comparator.naturalOrder()).orElseThrow();
        YearMonth gate=periodGate(true);
        YearMonth target=work.isBefore(gate)?gate:work;
        finishHold(id,minutes,worker.deptId());
        db.update("""
            INSERT INTO ot_post(request_id,destination,person_id,dept_id,minutes,work_month,pay_month,created_at)
            VALUES (?,?,?,?,?,?,?,?)
            """,id,destination,worker.personId(),worker.deptId(),minutes,work.toString(),target.toString(),clock.instant());
        if (comp) {
            LocalDate from=today().isBefore(target.atDay(1))?target.atDay(1):today();
            db.update("""
                INSERT INTO time_lot(id,person_id,valid_from,expires_on,granted_at,granted_minutes,lot_kind,source_ot)
                VALUES (?,?,?,?,?,?,'COMP',?)
                ""","CT-"+UUID.randomUUID(),worker.personId(),from,from.plusDays(89),clock.instant(),minutes,id);
        } else {
            int line=0;
            for (var p:parts) {
                db.update("""
                    INSERT INTO ot_pay_input(request_id,line_no,work_day,kind,minutes,rate_milli)
                    VALUES(?,?,?,?,?,?)
                    """,id,++line,p.day(),p.kind(),p.minutes(),p.rateMilli());
            }
        }
    }

    public record Alert(String name,String deptName,List<String> flags) {}
    public List<Alert> warnings(Actor actor) {
        if (!Set.of("MANAGER","DIRECTOR","HR").contains(actor.role())) return List.of();
        // Match both ends against the original reporting line and the live identity.
        return db.query("""
            SELECT DISTINCT r.worker_name,r.dept_name,r.plan_flags FROM ot_request r
            JOIN oa_assignment a ON a.id=r.assignment_id AND a.person_id=r.person_id
              AND a.dept_id=r.dept_id AND a.role_code=r.worker_role AND a.active
            JOIN oa_person p ON p.id=a.person_id AND p.active AND p.emp_no=r.emp_no
            JOIN oa_dept d ON d.id=a.dept_id AND d.entity_id=r.entity_id AND d.branch_id=r.branch_id
            JOIN oa_assignment m ON m.id=? AND m.person_id=? AND m.dept_id=? AND m.role_code=? AND m.active
            JOIN oa_person u ON u.id=m.person_id AND u.emp_no=? AND u.active
            JOIN oa_dept md ON md.id=m.dept_id AND md.entity_id=d.entity_id AND md.branch_id=d.branch_id
            WHERE r.stage NOT IN ('WITHDRAWN','REJECTED','VOID') AND r.plan_flags LIKE '%NEAR_LIMIT%'
              AND r.end_at>? AND (
                (a.manager_id=m.id AND (
                    (m.role_code='MANAGER' AND r.manager_id=m.id AND r.manager_person=u.id
                      AND r.manager_emp_no=u.emp_no AND m.dept_id=r.dept_id)
                    OR (m.role_code='DIRECTOR' AND r.manager_id IS NULL AND r.director_id=m.id
                      AND r.director_person=u.id AND r.director_emp_no=u.emp_no AND r.director_dept=m.dept_id)))
                OR EXISTS(SELECT 1 FROM ot_reviewer v WHERE v.entity_id=d.entity_id AND v.branch_id=d.branch_id
                    AND v.assignment_id=m.id AND v.person_id=u.id AND v.emp_no=u.emp_no AND v.dept_id=m.dept_id
                    AND m.role_code='HR'))
            """, (rs,n)->new Alert(rs.getString(1),rs.getString(2),Arrays.stream(rs.getString(3).split(","))
                .filter(s->s.endsWith("_NEAR_LIMIT")).toList()),
            actor.assignmentId(),actor.personId(),actor.deptId(),actor.role(),actor.empNo(),
            today().withDayOfMonth(1).atStartOfDay(ZONE).toInstant());
    }
}
