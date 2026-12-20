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
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public WorkspaceService(Directory directory, TimeService time, FinanceService finance, CollabService collab,
                            JdbcTemplate db, ObjectMapper mapper, Clock clock, ScheduleService schedule,
                            SealService seals, SealJournal journal, OvertimeService overtime, OvertimeLedger ledger, GovernanceService gov) {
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

    private Actor who(String token, boolean lock) {
        if (token.isBlank()) throw new ApiError(401, "SESSION_EXPIRED");
        // The same person gate protects both workspaces, login and termination.
        if (lock) {
            var ids = db.query("SELECT person_id FROM oa_session WHERE token_digest=? AND expires_at>?",
                (r,n) -> r.getString(1), digest(token), clock.instant());
            if (ids.isEmpty()) throw new ApiError(401, "SESSION_EXPIRED");
            db.queryForObject("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,ids.get(0));
        }
        var rows = db.query("""
            SELECT assignment_id, person_id, emp_no FROM oa_session
            WHERE token_digest=? AND expires_at > ?
            """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> {
            String seat = rs.getString(1);
            if (lock) {
                db.queryForObject("SELECT person_id FROM oa_assignment WHERE id=? FOR UPDATE",String.class,seat);
            }
            Actor actor = directory.require(seat);
            if (!actor.empNo().equals(rs.getString(3)) || !actor.personId().equals(rs.getString(2)))
                throw new ApiError(401, "SESSION_EXPIRED");
            return actor;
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
    public void denied(String token, String rid, String action, String code) {
        Actor actor = null;
        try { actor = who(token, false); } catch (ApiError ignored) {}
        recordEvent(actor, rid, action, null, code, false);
    }

    // Synthetic data sandbox only. This is deliberately separate from a normal workspace switch.
    @Transactional
    public Map<String,Object> session(String oldToken, String seatId, boolean demo, String rid) {
        if (!demo) {
            var active = who(oldToken, true);
            if (!active.personId().equals(directory.require(seatId).personId())) throw new ApiError(403, "FORBIDDEN");
        }
        Actor hint = directory.require(seatId);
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
        Actor actor = directory.require(seatId);
        if (!actor.equals(hint)) throw new ApiError(403,"FORBIDDEN");
        db.update("DELETE FROM oa_session WHERE token_digest=? OR (person_id=? AND expires_at<=?)",digest(oldToken),actor.personId(),clock.instant());
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expires = clock.instant().plus(Duration.ofHours(4));
        db.update("INSERT INTO oa_session VALUES(?,?,?,?,?)", digest(token), actor.assignmentId(),
            actor.personId(), actor.empNo(), expires);
        recordEvent(actor,rid,demo ? "demo.login" : "seat.switch",seatId,"OK",false);
        return Map.of("token",token, "expiresAt",expires, "requestId",rid);
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String token) {
        Actor me = who(token,false);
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
        snapshot.putAll(Map.of("actor", me, "seats", directory.seats(me.personId()), "time", time.view(me),
            "finance", finance.view(me), "collab", collab.view(me), "tasks", tasks,
            "serverTime",clock.instant(),"demoActors", directory.demoActors(), "calendar", schedule.view(me),
            "seal", sealView));
        return snapshot;
    }

    @Transactional
    public Map<String,Object> sealEvidence(String token, JsonNode body, String rid) {
        Actor actor = who(token,true);
        var evidence = journal.export(actor,body,rid);
        recordEvent(actor,rid,"seal.evidence",body.get("sealId").textValue(),"OK",true);
        return evidence;
    }

    @Transactional
    public Map<String,Object> execute(String token, String rid, String key, String action, JsonNode body) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{12,96}")) throw new ApiError(400,"KEY_REQUIRED");
        if (!body.isObject()) throw new ApiError(400, "INVALID_INPUT");
        Actor me = who(token, true);
        if ("AUDITOR".equals(me.role()) ||
            ("HR".equals(me.role()) && !"overtime.review".equals(action) && !action.startsWith("people.")) ||
            (Set.of("FINANCE","LEGAL").contains(me.role()) && !action.startsWith("records.")))
            throw new ApiError(403, "FORBIDDEN");
        String signature = digest(action + "\n" + body);
        var existing = db.query("""
            SELECT signature, result_json FROM oa_command
            WHERE assignment_id=? AND emp_no=? AND retry_key=?
            """, (rs,n) -> List.of(rs.getString(1),rs.getString(2)),me.assignmentId(),me.empNo(),key);
        if (!existing.isEmpty()) {
            var hit = existing.get(0);
            if (!hit.get(0).equals(signature)) throw new ApiError(409,"KEY_CONFLICT");
            try {
                recordEvent(me,rid,action,null,"REPLAY",false);
                return Map.of("ok",true,"requestId",rid,"replayed",true,"result",mapper.readTree(hit.get(1)));
            } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        }
        Object result;
        if (action.startsWith("time.")) result = time.command(me,action,body);
        else if (action.startsWith("finance.")) result = finance.command(me,action,body);
        else if (action.startsWith("collab.")) result = collab.command(me,action,body);
        else if (action.startsWith("calendar.")) result = schedule.command(me,action,body);
        else if (action.startsWith("seal.")) result = seals.command(me,action,body);
        else if (action.startsWith("people.") || action.startsWith("records.") || action.startsWith("gov."))
            result = gov.command(me,action,body);
        else if ("overtime.close".equals(action)) result = ledger.close(me,body);
        else if (action.startsWith("overtime.")) result = overtime.command(me,action,body);
        else throw new ApiError(400, "UNKNOWN_ACTION");
        JsonNode json = mapper.valueToTree(result);
        db.update("INSERT INTO oa_command VALUES(?,?,?,?,?,?)",me.assignmentId(),me.empNo(),key,signature,json.toString(),clock.instant());
        recordEvent(me,rid,action,json.path("id").asText(null),"OK",true);
        return Map.of("ok",true,"requestId",rid,"replayed",false,"result",json);
    }
}
