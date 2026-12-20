package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class SealJournal {
    private static final String ZERO = "0".repeat(64);
    private final JdbcTemplate db;
    private final SealPermit permit;
    private final Clock clock;
    public SealJournal(JdbcTemplate db, SealPermit permit, Clock clock) {
        this.db = db;
        this.permit = permit;
        this.clock = clock;
    }
    public record Scope(String entityId, String branchId) {}
    public record Event(String sealId, long sequence, String entityId, String branchId, String at,
                        String empNo, String assignmentId, String personId, String eventCode,
                        String objectId, String detail, String previous, String hash) {}
    private record Head(Scope scope, long count, String hash) {}

    private static ApiError denied() { return new ApiError(403,"FORBIDDEN"); }
    private static ApiError broken() { return new ApiError(409,"SEAL_AUDIT"); }

    private Scope scope(Actor actor) {
        return db.query("SELECT entity_id,branch_id FROM oa_dept WHERE id=?",
            (rs,i) -> new Scope(rs.getString(1),rs.getString(2)), actor.deptId())
            .stream().findFirst().orElseThrow(SealJournal::denied);
    }

    private Scope authorized(Actor actor) {
        Scope s = scope(actor);
        if (!"AUDITOR".equals(actor.role()) || db.queryForObject("""
            SELECT count(*) FROM seal_auditor WHERE assignment_id=? AND person_id=?
            AND emp_no=? AND entity_id=? AND branch_id=?
            """, Integer.class, actor.assignmentId(), actor.personId(), actor.empNo(),
            s.entityId(), s.branchId()) != 1) throw denied();
        return s;
    }

    public Map<String,Object> catalogue(Actor actor) {
        var s = authorized(actor);
        var seals = db.query("""
            SELECT h.seal_id, r.seal_name FROM seal_head h
            LEFT JOIN seal_registry r ON r.id=h.seal_id AND r.entity_id=h.entity_id AND r.branch_id=h.branch_id
            WHERE h.entity_id=? AND h.branch_id=? ORDER BY h.seal_id
            """, (rs,n) -> Map.of("id",rs.getString(1),"name",Objects.toString(rs.getString(2),"")),
            s.entityId(),s.branchId());
        return Map.of("scope",s, "seals",seals);
    }

    // Always after the domain lock. CREATE has no seal yet, but its generated ID is unique.
    private Optional<Head> lock(String seal) {
        return db.query("SELECT entity_id,branch_id,last_no,last_hash FROM seal_head WHERE seal_id=? FOR UPDATE",
            (rs,i) -> new Head(new Scope(rs.getString(1),rs.getString(2)),rs.getLong(3),rs.getString(4)),
            seal).stream().findFirst();
    }

    private String hash(Event e) {
        StringBuilder buf = new StringBuilder("seal.event.v1");
        for (String field : List.of(e.sealId(),Long.toString(e.sequence()),e.entityId(),e.branchId(),
                e.at(),e.empNo(),e.assignmentId(),e.personId(),e.eventCode(),e.objectId(),e.detail(),e.previous()))
            buf.append(field.getBytes(UTF_8).length).append(':').append(field);
        return permit.digest(buf.toString());
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void append(Actor actor, String sealId, String objectId, String event, String detail) {
        write(scope(actor),actor.empNo(),actor.assignmentId(),actor.personId(),sealId,objectId,event,detail);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void systemEvent(String sealId, String objectId, String event, String detail) {
        var scope = db.queryForObject("SELECT entity_id,branch_id FROM seal_registry WHERE id=?",
            (rs,i)->new Scope(rs.getString(1),rs.getString(2)),sealId);
        write(scope,"","","",sealId,objectId,event,detail);
    }

    private void write(Scope s,String emp,String seat,String person,String sealId,String objectId,String event,String detail) {
        Head head = lock(sealId).orElseGet(() -> {
            if (db.queryForObject("SELECT count(*) FROM seal_event WHERE seal_id=?",Integer.class,sealId) != 0)
                throw broken();
            db.update("INSERT INTO seal_head VALUES(?,?,?,?,?)",sealId,s.entityId(),s.branchId(),0,ZERO);
            return new Head(s,0,ZERO);
        });
        if (!s.equals(head.scope())) throw denied();
        long seq = head.count() + 1;
        Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String digest = hash(new Event(sealId,seq,s.entityId(),s.branchId(),at.toString(),emp,
            seat,person,event,objectId,detail,head.hash(),""));
        db.update("INSERT INTO seal_event VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",sealId,seq,s.entityId(),s.branchId(),
            at,emp,seat,person,event,objectId,detail,head.hash(),digest);
        if (db.update("""
                UPDATE seal_head SET last_no=?, last_hash=?
                WHERE seal_id=? AND last_no=? AND last_hash=?
                """,seq,digest,sealId,head.count(),head.hash()) != 1) throw broken();
    }

    private static Instant instant(JsonNode filters, String field) {
        if (!filters.has(field)) return null;
        try { return Instant.parse(Inputs.text(filters,field,48)); }
        catch (DateTimeException e) { throw new ApiError(400,"INVALID_INPUT"); }
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> export(Actor actor, JsonNode filters, String requestId) {
        var s = authorized(actor);
        filters.fieldNames().forEachRemaining(k -> {
            if (!Set.of("sealId","empNo","from","until").contains(k)) throw new ApiError(400,"INVALID_INPUT");
        });
        String seal = Inputs.text(filters,"sealId",96);
        String emp = filters.has("empNo") ? Inputs.text(filters,"empNo",96) : "";
        Instant from = instant(filters,"from"), until = instant(filters,"until");
        if (from!=null && until!=null && !until.isAfter(from)) throw new ApiError(400,"INVALID_INPUT");
        Head head = lock(seal).filter(h->s.equals(h.scope())).orElseThrow(SealJournal::denied);
        // Validate the full chain, then filter. A filtered extract is not a stand-alone proof.
        List<Event> rows = db.query("SELECT * FROM seal_event WHERE seal_id=? ORDER BY seq_no",
            (rs,n) -> new Event(rs.getString("seal_id"),rs.getLong("seq_no"),rs.getString("entity_id"),
                rs.getString("branch_id"),rs.getObject("occurred_at",OffsetDateTime.class).toInstant().toString(),
                rs.getString("emp_no"),rs.getString("assignment_id"),rs.getString("person_id"),
                rs.getString("event_code"),rs.getString("object_id"),rs.getString("detail"),
                rs.getString("prev_hash"),rs.getString("event_hash")),seal);
        List<Event> selected = new ArrayList<>();
        String prev = ZERO;
        long n = 0;
        for (var row : rows) {
            if (!row.entityId().equals(s.entityId()) || !row.branchId().equals(s.branchId())
                    || ++n!=row.sequence() || !prev.equals(row.previous()) || !hash(row).equals(row.hash())) throw broken();
            prev = row.hash();
            Instant at = Instant.parse(row.at());
            if ((emp.isEmpty() || emp.equals(row.empNo())) && (from==null || !at.isBefore(from))
                    && (until==null || at.isBefore(until))) selected.add(row);
        }
        if (n==0 || n!=head.count() || !prev.equals(head.hash())) throw broken();
        append(actor,seal,requestId,"EXPORT","selection="+permit.digest(filters.toString())+";events="+selected.size());
        return Map.of("format","PILOT_ONLY_SEAL_EVENTS_V1", "requestId",requestId, "scope",s, "filters",filters,
            "chainLength",n,"headHash",prev, "events",selected,"exportedBy",actor.empNo(),"exportedAt",clock.instant());
    }
}
