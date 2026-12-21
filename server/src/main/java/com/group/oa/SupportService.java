package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All calls are inside WorkspaceService's transaction and authenticated assignment scope. */
@Service
public class SupportService {
    private static final String ID = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final Set<String> CLIENT_CODES = Set.of("NETWORK_ERROR","REQUEST_TIMEOUT","RENDER_ERROR",
        "CLIENT_ERROR","INCOMPLETE_RESPONSE","GATEWAY_ERROR");
    private final JdbcTemplate db;
    private final Clock clock;
    private final CollabDesk desk;

    public SupportService(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.clock = clock;
        desk = new CollabDesk(db,directory,clock);
    }

    // A route alone is insufficient. Recheck the named duty grant against live directory data.
    private static final String DUTY = """
        SELECT g.assignment_id FROM oa_support_duty g
        JOIN collab_route r ON r.handler=g.assignment_id AND r.site='OA-SERVICE'
             AND r.category='DIAGNOSTIC' AND r.queue_code='OA-IT'
        JOIN oa_assignment a ON a.id=g.assignment_id AND a.active AND a.person_id=g.person_id
             AND a.dept_id=g.dept_id AND a.role_code=g.role_code
        JOIN oa_person p ON p.id=g.person_id AND p.active AND p.emp_no=g.emp_no
        JOIN oa_dept d ON d.id=a.dept_id AND d.branch_id=g.branch_id AND d.entity_id=g.entity_id
        JOIN oa_demo_assignment x ON x.assignment_id=g.assignment_id AND x.emp_no=g.emp_no
             AND x.person_id=g.person_id AND x.role_code=g.role_code
        """;

    static boolean onDuty(JdbcTemplate db, String assignment) {
        return !db.queryForList(DUTY + " WHERE g.assignment_id=?",String.class,assignment).isEmpty();
    }

    void failure(Directory.DemoSeat seat, String scope, String rid, String area, int status, String code) {
        db.update("""
            INSERT INTO oa_diagnostic(request_id,owner_scope,entity_id,branch_id,area,code,http_status,source,created_at)
            VALUES (?,?,?,?,?,?,?,'SERVER',?)
            """,rid,scope,seat==null ? null : seat.entity(),seat==null ? null : seat.branch(),
            area,code,status,clock.instant());
    }

    private record Symptom(String area, String code, int status, String ticket) {}
    private static ApiError unavailable() { return new ApiError(403,"REPORT_UNAVAILABLE"); }

    Map<String,String> report(Directory.DemoSeat seat, String scope, JsonNode body) {
        String rid = Inputs.text(body,"requestId",64);
        boolean local = rid.startsWith("LOCAL-");
        if (!rid.matches((local ? "LOCAL-" : "") + ID)) throw CollabService.invalid();
        String clientCode = null;
        if (local) {
            CollabService.fields(body,"requestId","code");
            clientCode = Inputs.text(body,"code",32);
            if (!CLIENT_CODES.contains(clientCode)) throw CollabService.invalid();
        } else CollabService.fields(body,"requestId");
        var now = clock.instant();
        var found = db.query("""
            SELECT area,code,http_status,ticket_id FROM oa_diagnostic
            WHERE request_id=? AND owner_scope=? AND created_at>=? FOR UPDATE
            """,(r,n)->new Symptom(r.getString(1),r.getString(2),r.getInt(3),r.getString(4)),
            rid,scope,now.minusSeconds(86400));
        if (found.isEmpty() && !local) throw unavailable();
        Symptom symptom = found.isEmpty() ? new Symptom("CLIENT",clientCode,0,null) : found.get(0);
        if (local && !symptom.code().equals(clientCode)) throw unavailable();
        if (symptom.ticket()!=null) return Map.of("id",symptom.ticket());
        // WorkspaceService holds the person lock. Retried receipts do not consume a second slot.
        if (db.queryForObject("SELECT count(*) FROM oa_diagnostic WHERE owner_scope=? AND reported_at>?",
            Integer.class,scope,now.minusSeconds(60)) >= 5) throw new ApiError(429,"RATE_LIMITED");
        if (db.queryForList(DUTY + " WHERE g.entity_id=? AND g.branch_id=?",String.class,
            seat.entity(),seat.branch()).isEmpty()) throw new ApiError(503,"SUPPORT_UNAVAILABLE");
        if (local) {
            if (!db.queryForList("SELECT request_id FROM oa_diagnostic WHERE request_id=?",String.class,rid).isEmpty())
                throw unavailable();
            db.update("""
                INSERT INTO oa_diagnostic(request_id,owner_scope,entity_id,branch_id,area,code,http_status,source,created_at)
                VALUES(?,?,?,?,'CLIENT',?,0,'CLIENT',?)
                """,rid,scope,seat.entity(),seat.branch(),clientCode,now);
        }
        String group = symptom.area()+"/"+symptom.status()+"/"+symptom.code();
        String ticket = desk.diagnostic(seat.actor().assignmentId(),group,scope);
        if (db.update("""
            UPDATE oa_diagnostic SET ticket_id=?,reported_at=?
            WHERE request_id=? AND owner_scope=? AND ticket_id IS NULL
            """,ticket,now,rid,scope)!=1) throw unavailable();
        return Map.of("id",ticket);
    }

    record Receipt(String id,String state,String createdAt) {}
    List<Receipt> mine(Actor me,String scope) {
        return db.query("""
            SELECT t.id,CASE WHEN t.confirmed_at IS NULL THEN i.state ELSE 'CLOSED' END,t.created_at
              FROM collab_ticket t JOIN collab_incident i ON i.id=t.incident_id
             WHERE t.reporter=? AND EXISTS(SELECT 1 FROM oa_diagnostic d WHERE d.ticket_id=t.id AND d.owner_scope=?)
             ORDER BY CASE WHEN t.confirmed_at IS NULL THEN 0 ELSE 1 END,t.created_at DESC LIMIT 50
            """,(r,n)->new Receipt(r.getString(1),r.getString(2),r.getTimestamp(3).toInstant().toString()),
            me.assignmentId(),scope);
    }

    Object confirm(Actor me,String scope,JsonNode body) {
        String ticket = Inputs.text(body,"id",64);
        if (db.queryForList("SELECT ticket_id FROM oa_diagnostic WHERE ticket_id=? AND owner_scope=?",
            String.class,ticket,scope).isEmpty()) throw unavailable();
        return desk.command(me,"collab.confirm",body,scope);
    }

    record Group(String area,String code,int status,long count,String lastSeen,boolean alert) {}
    record Report(String requestId,String code,String area,int status,String incidentId,String state,
                  String source,String createdAt) {}

    Map<String,Object> monitor(Directory.DemoSeat seat) {
        if (!onDuty(db,seat.actor().assignmentId())) throw new ApiError(403,"FORBIDDEN");
        var now = clock.instant();
        var groups = db.query("""
            SELECT area,code,http_status,count(*),max(created_at)
            FROM oa_diagnostic WHERE created_at>=? AND ((entity_id=? AND branch_id=?) OR owner_scope IS NULL)
            GROUP BY area,code,http_status ORDER BY count(*) DESC,area,code,http_status
            """,(r,n)->{
                int status = r.getInt(3);
                long count = r.getLong(4);
                boolean alert = status>=500 || "SEAL_AUDIT".equals(r.getString(2))
                    || (status==403 && count>=5) || (status==0 && count>=3);
                return new Group(r.getString(1),r.getString(2),status,count,
                    r.getTimestamp(5).toInstant().toString(),alert);
            },now.minusSeconds(900),seat.entity(),seat.branch());
        var reports = db.query("""
            SELECT d.request_id,d.code,d.area,d.http_status,i.id,i.state,d.source,d.reported_at
            FROM oa_diagnostic d JOIN collab_ticket t ON t.id=d.ticket_id
            JOIN collab_incident i ON i.id=t.incident_id
            WHERE d.entity_id=? AND d.branch_id=? AND d.reported_at IS NOT NULL
            ORDER BY d.reported_at DESC,d.request_id LIMIT 50
            """,(r,n)->new Report(r.getString(1),r.getString(2),r.getString(3),r.getInt(4),
                r.getString(5),r.getString(6),r.getString(7),r.getTimestamp(8).toInstant().toString()),
            seat.entity(),seat.branch());
        return Map.of("windowMinutes",15,"generatedAt",now.toString(),"groups",groups,"reports",reports,
            "total",groups.stream().mapToLong(Group::count).sum(),"alerts",groups.stream().filter(Group::alert).count());
    }
}
