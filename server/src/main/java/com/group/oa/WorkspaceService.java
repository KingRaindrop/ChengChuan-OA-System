package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class WorkspaceService {
    private final Directory directory;
    private final TimeService time;
    private final FinanceService finance;
    private final CollabService collab;
    private final ScheduleService schedule;
    private final SealService seals;
    private final SealJournal journal;
    private final OvertimeService overtime;
    private final OvertimeLedger ledger;
    private final GovernanceService gov;
    private final SupportService support;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public WorkspaceService(Directory directory, TimeService time, FinanceService finance, CollabService collab,
                            JdbcTemplate db, ObjectMapper mapper, Clock clock, ScheduleService schedule,
                            SealService seals, SealJournal journal, OvertimeService overtime, OvertimeLedger ledger, GovernanceService gov,
                            SupportService support) {
        this.support = support;
        this.gov = gov;
        this.overtime = overtime;
        this.ledger = ledger;
        this.seals = seals;
        this.journal = journal;
        this.schedule = schedule;
        this.directory = directory;
        this.time = time;
        this.finance = finance;
        this.collab = collab;
        this.db = db;
        this.mapper = mapper;
        this.clock = clock;
    }

    private String digest(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private String scope(Directory.DemoSeat seat) {
        Actor a = seat.actor();
        return digest(mapper.createArrayNode().add(a.personId()).add(a.empNo()).add(a.assignmentId())
            .add(a.deptId()).add(a.role()).add(a.managerId()).add(seat.branch()).add(seat.entity()).toString());
    }

    private Directory.DemoSeat who(String token, boolean lock) {
        if (token.isBlank()) throw new ApiError(401, "SESSION_EXPIRED");
        // The same person gate protects both workspaces, login and termination.
        if (lock) {
            var ids = db.query("SELECT person_id FROM oa_session WHERE token_digest=? AND expires_at>?",
                (r,n) -> r.getString(1), digest(token), clock.instant());
            if (ids.isEmpty()) throw new ApiError(401, "SESSION_EXPIRED");
            db.queryForObject("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,ids.get(0));
        }
        var rows = db.query("""
            SELECT assignment_id, person_id, emp_no, scope_digest FROM oa_session
            WHERE token_digest=? AND expires_at > ?
            """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> {
            String seat = rs.getString(1);
            if (lock) {
                db.queryForObject("SELECT person_id FROM oa_assignment WHERE id=? FOR UPDATE",String.class,seat);
            }
            var current = directory.demoSeat(seat,true);
            Actor actor = current.actor();
            if (!actor.empNo().equals(rs.getString(3)) || !actor.personId().equals(rs.getString(2))
                || !scope(current).equals(rs.getString(4)))
                throw new ApiError(401, "SESSION_EXPIRED");
            return current;
        }, digest(token), clock.instant());
        if (rows.isEmpty()) throw new ApiError(401, "SESSION_EXPIRED");
        return rows.get(0);
    }

    private void recordEvent(Actor actor, String rid, String type, String object, String outcome, boolean publish) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO oa_audit VALUES(?,?,?,?,?,?,?,?,?)", id, rid, type,
            actor == null ? null : actor.personId(), actor == null ? null : actor.empNo(),
            actor == null ? null : actor.assignmentId(), object, outcome, clock.instant());
        if (publish) db.update("INSERT INTO oa_outbox(id,created_at) VALUES (?,?)",id,clock.instant());
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void denied(String token, String rid, String action, int status, String code) {
        Directory.DemoSeat seat = null;
        try { seat = who(token, false); } catch (ApiError ignored) {}
        recordEvent(seat == null ? null : seat.actor(), rid, action, null, code, false);
        support.failure(seat, seat == null ? null : scope(seat), rid, FailureRecorder.area(action), status, code);
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> monitor(String token, String rid) {
        var current = who(token,false);
        var summary = support.monitor(current);
        recordEvent(current.actor(),rid,"support.monitor",null,"OK",false);
        return summary;
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> myReports(String token) {
        var current = who(token,false);
        return Map.of("tickets",support.mine(current.actor(),scope(current)));
    }

    // Synthetic data sandbox only. This is deliberately separate from a normal workspace switch.
    @Transactional
    public Map<String,Object> session(String oldToken, String seatId, boolean demo, String rid) {
        Actor active = demo ? null : who(oldToken, true).actor();
        var requested = directory.demoSeat(seatId,false);
        Actor hint = requested.actor();
        if (!demo && !active.personId().equals(hint.personId())) throw new ApiError(403, "FORBIDDEN");
        // A demo switch can replace someone else's token. Take the operator before the
        // worker, matching HR freeze/asset handover. Never lock unrelated expired sessions.
        if (demo && !oldToken.isBlank()) {
            var previous=db.query("SELECT person_id FROM oa_session WHERE token_digest=?",
                (rs,n)->rs.getString(1),digest(oldToken));
            if(!previous.isEmpty() && !hint.personId().equals(previous.get(0))) {
                db.queryForList("""
                    SELECT p.id FROM oa_person p WHERE p.id IN (?,?)
                    ORDER BY CASE WHEN EXISTS(SELECT 1 FROM oa_assignment a WHERE a.person_id=p.id
                        AND a.role_code IN ('HR','DIRECTOR')) THEN 0 ELSE 1 END, p.id FOR UPDATE
                    """,String.class,hint.personId(),previous.get(0));
            }
        }
        db.queryForObject("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,hint.personId());
        db.queryForObject("SELECT id FROM oa_assignment WHERE id=? FOR UPDATE",String.class,seatId);
        var current = directory.demoSeat(seatId,false);
        if (!current.equals(requested)) throw new ApiError(403,"FORBIDDEN");
        Actor actor = current.actor();
        db.update("DELETE FROM oa_session WHERE token_digest=? OR (person_id=? AND expires_at<=?)",digest(oldToken),actor.personId(),clock.instant());
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expires = clock.instant().plus(Duration.ofHours(4));
        db.update("""
            INSERT INTO oa_session(token_digest,assignment_id,person_id,emp_no,expires_at,scope_digest)
            VALUES(?,?,?,?,?,?)
            """, digest(token), actor.assignmentId(), actor.personId(), actor.empNo(), expires, scope(current));
        recordEvent(actor,rid,demo ? "demo.login" : "seat.switch",seatId,"OK",false);
        return Map.of("token",token, "expiresAt",expires, "requestId",rid);
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String token) {
        var current = who(token,false);
        Actor me = current.actor();
        if ("AUDITOR".equals(me.role())) {
            return Map.of("actor",me, "auditSeals",journal.catalogue(me), "serverTime",clock.instant(),
                "demoActors",directory.demoActors());
        }
        var governance = gov.view(me);
        if (Set.of("LEGAL","FINANCE").contains(me.role()))
            return Map.of("actor",me, "demoActors",directory.demoActors(), "serverTime",clock.instant(),
                "tasks",List.of(), "governance",governance);
        if ("HR".equals(me.role())) {
            return Map.of("actor",me, "demoActors",directory.demoActors(), "serverTime",clock.instant(),
                "tasks",List.of(), "governance",governance, "overtime",overtime.workspace(me,new ArrayList<>()),
                "overtimeAlerts",ledger.warnings(me));
        }
        List<Task> tasks = new ArrayList<>(time.tasks(me));
        tasks.addAll(finance.tasks(me));
        var sealView = seals.workspace(me,tasks);
        var overtimeView = overtime.workspace(me,tasks);
        tasks.sort(Comparator.comparing((Task t) -> Instant.parse(t.createdAt())).reversed().thenComparing(Task::id));
        var snapshot = new LinkedHashMap<String,Object>();
        snapshot.put("governance",governance);
        snapshot.put("overtime",overtimeView);
        snapshot.put("overtimeAlerts",ledger.warnings(me));
        snapshot.putAll(Map.of("actor", me, "seats", directory.demoSeats(me.personId()), "time", time.view(me),
            "finance", finance.view(me), "collab", collab.view(me,scope(current)), "tasks", tasks,
            "serverTime",clock.instant(),"demoActors", directory.demoActors(), "calendar", schedule.view(me),
            "seal", sealView));
        return snapshot;
    }

    @Transactional
    public Map<String,Object> sealEvidence(String token, JsonNode body, String rid) {
        Actor actor = who(token,true).actor();
        var evidence = journal.export(actor,body,rid);
        recordEvent(actor,rid,"seal.evidence",body.get("sealId").textValue(),"OK",true);
        return evidence;
    }

    @Transactional
    public Map<String,Object> execute(String token, String rid, String key, String action, JsonNode body) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{12,96}")) throw new ApiError(400,"KEY_REQUIRED");
        if (!body.isObject()) throw new ApiError(400, "INVALID_INPUT");
        var current = who(token, true);
        Actor me = current.actor();
        boolean supportAction = "collab.report".equals(action) || "support.confirm".equals(action);
        if (!supportAction && ("AUDITOR".equals(me.role()) ||
            ("HR".equals(me.role()) && !"overtime.review".equals(action) && !action.startsWith("people.")) ||
            (Set.of("FINANCE","LEGAL").contains(me.role()) && !action.startsWith("records."))))
            throw new ApiError(403, "FORBIDDEN");
        String signature = digest(action + "\n" + body);
        var existing = db.query("""
            SELECT signature, result_json, scope_digest FROM oa_command
            WHERE assignment_id=? AND emp_no=? AND retry_key=?
            """, (rs,n) -> Arrays.asList(rs.getString(1),rs.getString(2),rs.getString(3)),me.assignmentId(),me.empNo(),key);
        if (!existing.isEmpty()) {
            var hit = existing.get(0);
            // A legacy receipt or an old department's receipt still reserves its key.
            if (!hit.get(0).equals(signature) || !scope(current).equals(hit.get(2))) throw new ApiError(409,"KEY_CONFLICT");
            try {
                recordEvent(me,rid,action,null,"REPLAY",false);
                return Map.of("ok",true,"requestId",rid,"replayed",true,"result",mapper.readTree(hit.get(1)));
            } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        }
        Object result;
        if ("collab.report".equals(action)) result = support.report(current,scope(current),body);
        else if ("support.confirm".equals(action)) result = support.confirm(me,scope(current),body);
        else if (action.startsWith("time.")) result = time.command(me,action,body);
        else if (action.startsWith("finance.")) result = finance.command(me,action,body);
        else if (action.startsWith("collab.")) result = collab.command(me,action,body,scope(current));
        else if (action.startsWith("calendar.")) result = schedule.command(me,action,body);
        else if (action.startsWith("seal.")) result = seals.command(me,action,body);
        else if (action.startsWith("people.") || action.startsWith("records.") || action.startsWith("gov."))
            result = gov.command(me,action,body);
        else if ("overtime.close".equals(action)) result = ledger.close(me,body);
        else if (action.startsWith("overtime.")) result = overtime.command(me,action,body);
        else throw new ApiError(400, "UNKNOWN_ACTION");
        JsonNode json = mapper.valueToTree(result);
        db.update("""
            INSERT INTO oa_command(assignment_id,emp_no,retry_key,signature,result_json,created_at,scope_digest)
            VALUES(?,?,?,?,?,?,?)
            """,me.assignmentId(),me.empNo(),key,signature,json.toString(),clock.instant(),scope(current));
        recordEvent(me,rid,action,json.path("id").asText(null),"OK",true);
        return Map.of("ok",true,"requestId",rid,"replayed",false,"result",json);
    }
}
