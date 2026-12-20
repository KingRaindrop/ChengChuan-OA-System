package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.group.oa.SealRegistry.Seal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class SealService {
    private final JdbcTemplate db;
    private final Directory directory;
    private final SealRegistry registry;
    private final SealPermit permit;
    private final SealJournal journal;
    private final Clock clock;

    public SealService(JdbcTemplate db, Directory directory, SealRegistry registry,
                       SealPermit permit, SealJournal journal, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.registry = registry;
        this.permit = permit;
        this.journal = journal;
        this.clock = clock;
    }

    @Transactional
    public void seed() { registry.seed(); }

    public record Comparison(String observedText, int actualCount) {}
    public record SealRequest(String id, String sealId, String sealName, String title, String body,
        String mode, int count, String createdAt, String applicant, String stage, String route,
        String digest, String expiresAt, String dueAt, String purchaseId,
        boolean canExecute, boolean canReturn, boolean canCancel, boolean overdue, Comparison comparison) {}

    private record Seat(String id, String person) {
        static Seat of(Actor a) { return new Seat(a.assignmentId(), a.personId()); }
        boolean is(Actor a) { return a != null && a.assignmentId().equals(id) && a.personId().equals(person); }
    }
    private record Form(String id, String sealId, String sealName, String sealType, long version,
        String entity, String branch, String dept, String deptName, Seat owner, String applicant,
        Seat manager, Seat director, Seat keeper, String title, String body, String digest,
        String mode, int copies, String purchase, Instant created, Instant due) {}
    private record Row(Form f, String snapshot, String stage, String route, String managerVote,
                       String directorVote, Instant approved, Instant expires, String cipher) {}
    private record Projection(SealRequest request, Task task) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
    private static Seat seat(ResultSet rs, String prefix) throws SQLException {
        String id = rs.getString(prefix + "_id");
        return id == null ? null : new Seat(id, rs.getString(prefix + "_person"));
    }
    private static final RowMapper<Row> ROW = (rs, n) -> new Row(new Form(
        rs.getString("id"), rs.getString("seal_id"), rs.getString("seal_name"), rs.getString("seal_type"),
        rs.getLong("seal_version"), rs.getString("entity_id"), rs.getString("branch_id"),
        rs.getString("dept_id"), rs.getString("dept_name"), seat(rs, "applicant"), rs.getString("applicant_name"),
        seat(rs, "manager"), seat(rs, "director"), seat(rs, "keeper"), rs.getString("title"),
        rs.getString("source_text"), rs.getString("content_digest"), rs.getString("use_mode"),
        rs.getInt("copies"), rs.getString("purchase_id"), instant(rs, "created_at"), instant(rs, "due_at")),
        rs.getString("snapshot_digest"), rs.getString("stage"), rs.getString("route"),
        rs.getString("manager_vote"), rs.getString("director_vote"), instant(rs, "approved_at"),
        instant(rs, "expires_at"), rs.getString("permit_cipher"));

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static String iso(Instant value) { return value == null ? null : value.toString(); }
    private static ApiError invalid() { return new ApiError(400, "INVALID_INPUT"); }
    private static ApiError forbidden() { return new ApiError(403, "FORBIDDEN"); }
    private static ApiError conflict(String code) { return new ApiError(409, code); }
    private static void changed(int count) {
        if (count != 1) throw conflict("CONFLICT");
    }
    private Actor current(Actor actor) {
        Actor live = directory.require(actor.assignmentId());
        if (!actor.equals(live)) throw forbidden();
        return live;
    }

    private static void fields(JsonNode body, String... names) {
        if (!body.isObject()) throw invalid();
        var allowed = Set.of(names);
        body.fieldNames().forEachRemaining(k -> { if (!allowed.contains(k)) throw invalid(); });
    }
    // Treat all evidence literally. Trimming either original or observed text would mask a substitution.
    private static String text(JsonNode json, String key, int max, boolean allowEmpty) {
        JsonNode value = json.path(key);
        if (!value.isTextual()) throw invalid();
        String raw = value.textValue();
        if (raw.length() > max || (!allowEmpty && raw.isBlank()) || raw.indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(raw)) throw invalid();
        return raw;
    }

    // Versioned UTF-8 byte lengths distinguish delimiters, null and empty fields. All instants
    // have the same precision as the persisted TIMESTAMP(6) values before either digest is made.
    private static String frame(Object... values) {
        StringBuilder out = new StringBuilder();
        for (Object value : values) {
            if (value == null) { out.append("-1:"); continue; }
            String s = value.toString();
            out.append(s.getBytes(StandardCharsets.UTF_8).length).append(':').append(s);
        }
        return out.toString();
    }
    private String snapshot(Form f) {
        return permit.digest(frame("seal.form.v1", f.id, f.sealId, f.sealName, f.sealType, f.version,
            f.entity, f.branch, f.dept, f.deptName, f.owner.id, f.owner.person, f.applicant,
            f.manager.id, f.manager.person, f.director == null ? null : f.director.id,
            f.director == null ? null : f.director.person, f.keeper.id, f.keeper.person,
            f.title, f.digest, f.mode, f.copies, f.purchase, f.created, f.due));
    }
    private static String binding(String snapshot, Instant approved, Instant expires) {
        return frame("seal.permit.v1", snapshot, approved, expires);
    }
    private boolean intact(Row r) {
        return permit.digest(r.f.body).equals(r.f.digest) && snapshot(r.f).equals(r.snapshot);
    }
    private boolean validPermit(Row r) {
        return "APPROVE".equals(r.managerVote) && (r.f.director == null || "APPROVE".equals(r.directorVote))
            && r.expires != null && r.approved != null && r.cipher != null
            && permit.valid(r.cipher, binding(r.snapshot, r.approved, r.expires));
    }
    private static boolean due(Instant deadline, Instant now) {
        return deadline != null && !now.isBefore(deadline);
    }
    private static Instant loanDue(JsonNode body, Instant now) {
        try {
            Instant due = OffsetDateTime.parse(Inputs.text(body, "dueAt", 48))
                .toInstant().truncatedTo(ChronoUnit.MICROS);
            if (!due.isAfter(now) || due.isAfter(now.plus(Duration.ofDays(7)))) throw invalid();
            return due;
        } catch (DateTimeParseException e) { throw invalid(); }
    }

    private Map<String, Actor> people() {
        return directory.active().stream().collect(Collectors.toMap(Actor::assignmentId, a -> a));
    }
    private boolean inBranch(Actor a, Seal seal) {
        return db.queryForObject("SELECT COUNT(*) FROM oa_dept WHERE id=? AND entity_id=? AND branch_id=?",
            Integer.class, a.deptId(), seal.entityId(), seal.branchId()) == 1;
    }
    private boolean purchaseValid(Form f, boolean lock) {
        if (f.purchase == null) return true;
        return db.query("""
            SELECT id FROM fin_request WHERE id=? AND applicant=? AND applicant_person=? AND dept_id=?
            AND kind='PURCHASE' AND status='APPROVED'
            """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> rs.getString(1),
            f.purchase, f.owner.id, f.owner.person, f.dept).size() == 1;
    }
    private static boolean scope(Form f, Seal seal) {
        return seal != null && seal.id().equals(f.sealId) && seal.entityId().equals(f.entity)
            && seal.branchId().equals(f.branch) && seal.deptId().equals(f.dept);
    }
    private static boolean live(Form f, Seal seal) {
        return scope(f, seal) && "ACTIVE".equals(seal.state()) && seal.version() == f.version
            && f.sealType.equals(seal.type()) && f.keeper.id.equals(seal.keeperId());
    }
    private boolean authorized(Form f, Seal seal, Map<String, Actor> actors) {
        Actor owner = actors.get(f.owner.id), manager = actors.get(f.manager.id);
        if (!f.owner.is(owner) || !f.manager.is(manager) || !f.keeper.is(actors.get(f.keeper.id))
                || !registry.keeperCurrent(seal) || !registry.applicantCurrent(owner, seal)
                || !f.manager.id.equals(owner.managerId()) || !manager.deptId().equals(f.dept)
                || !"MANAGER".equals(manager.role())) return false;
        if (f.director == null) return !doubleReview(f.sealType, f.mode);
        Actor director = actors.get(f.director.id);
        return f.director.is(director) && f.director.id.equals(manager.managerId())
            && "DIRECTOR".equals(director.role()) && inBranch(director, seal);
    }
    private static boolean doubleReview(String sealType, String mode) {
        return "OFFICIAL".equals(sealType) || "LOAN".equals(mode);
    }

    public Map<String, Object> view(Actor actor) {
        return workspace(actor, new ArrayList<>());
    }

    // The inbox and register must reflect the same expiry check and current seat.
    Map<String, Object> workspace(Actor actor, List<Task> tasks) {
        Actor a = current(actor);
        var catalog = registry.view(a);
        var purchases = db.query("""
            SELECT id,title FROM fin_request WHERE applicant=? AND applicant_person=? AND dept_id=?
            AND kind='PURCHASE' AND status='APPROVED' ORDER BY created_at DESC,id
            """, (rs, n) -> Map.of("id", rs.getString(1), "title", rs.getString(2)),
            a.assignmentId(), a.personId(), a.deptId());
        var rows = projections(a, catalog.seals());
        rows.stream().map(Projection::task).filter(Objects::nonNull).forEach(tasks::add);
        return Map.of("registry", catalog, "requests", rows.stream()
            .map(Projection::request).toList(), "purchases", purchases);
    }

    public List<Task> tasks(Actor actor) {
        Actor a = current(actor);
        return projections(a, registry.view(a).seals()).stream().map(Projection::task)
            .filter(Objects::nonNull).toList();
    }

    private List<Projection> projections(Actor a, List<Seal> seals) {
        String who = a.assignmentId();
        var rows = db.query("""
            SELECT * FROM seal_request WHERE applicant_id=? OR manager_id=? OR director_id=? OR keeper_id=?
            ORDER BY created_at DESC,id
            """, ROW, who, who, who, who);
        var index = seals.stream().collect(Collectors.toMap(Seal::id, s -> s));
        var actors = people();
        Instant now = now();
        var result = new ArrayList<Projection>();
        for (Row r : rows) {
            Form f = r.f;
            Seal seal = index.get(f.sealId);
            if (!scope(f, seal)) continue;
            boolean owner = f.owner.is(a) && f.dept.equals(a.deptId());
            boolean manager = f.manager.is(a) && "MANAGER".equals(a.role()) && f.dept.equals(a.deptId());
            boolean director = f.director != null && f.director.is(a) && "DIRECTOR".equals(a.role());
            boolean pending = r.stage.equals("PENDING");
            boolean ready = r.stage.equals("READY");
            boolean loaned = r.stage.equals("LOANED");
            boolean currentReviewer = pending && ((manager && r.route.equals("MANAGER"))
                || (director && r.route.equals("DIRECTOR")));
            boolean voted = (manager && r.managerVote != null) || (director && r.directorVote != null);
            boolean justSuspended = "FLAGGED".equals(r.stage) && "SUSPENDED".equals(seal.state())
                && seal.version()==f.version+1 && f.keeper.id.equals(seal.keeperId());
            boolean keeper = f.keeper.is(a) && (live(f, seal) || justSuspended) && registry.keeperCurrent(seal);
            if (!owner && !currentReviewer && !voted && !keeper) continue;

            String stage = r.stage;
            if (pending || ready) {
                if (!live(f, seal) || !intact(r) || !authorized(f, seal, actors) || !purchaseValid(f, false)) {
                    stage = "REVOKED";
                } else if (due(f.due, now) || (ready && (due(r.expires, now) || !validPermit(r)))) {
                    stage = "EXPIRED";
                }
            }
            boolean canReview = currentReviewer && stage.equals("PENDING");
            boolean keeperView = keeper && Set.of("READY", "LOANED", "ARCHIVED", "FLAGGED").contains(stage);
            if (!owner && !canReview && !voted && !keeperView) continue;
            boolean cancel = owner && (pending || ready);
            boolean execute = keeperView && stage.equals("READY") && !registry.onLoan(f.sealId);
            boolean overdue = loaned && due(f.due, now);
            Comparison comparison = "FLAGGED".equals(r.stage) ? db.query("""
                SELECT observed_text,actual_count FROM seal_discrepancy WHERE request_id=?
                """, (rs,i) -> new Comparison(rs.getString(1),rs.getInt(2)), f.id).stream().findFirst().orElse(null) : null;
            var request = new SealRequest(f.id, f.sealId, f.sealName, f.title, f.body, f.mode,
                f.copies, iso(f.created), f.applicant, stage, r.route, f.digest, iso(r.expires),
                iso(f.due), f.purchase, execute, keeperView && loaned, cancel, overdue, comparison);
            Task task = null;
            if (owner || canReview || voted) {
                String status = switch (r.stage) {
                    case "PENDING", "WITHDRAWN", "REJECTED" -> r.stage;
                    default -> "APPROVED";
                };
                String progress = stage.equals("REVOKED") || (stage.equals("EXPIRED") && pending)
                    ? "SEAL_REVOKED" : "SEAL_" + (pending ? r.route : status);
                task = new Task(f.id, "SEAL", f.title, f.applicant, f.deptName,
                    f.sealName + " × " + f.copies, iso(f.created), status, canReview, cancel, progress, owner);
            }
            result.add(new Projection(request, task));
        }
        return result;
    }

    @Transactional
    public Map<String, String> command(Actor actor, String action, JsonNode body) {
        Actor a = current(actor);
        String id = switch (action) {
            case "seal.change", "seal.review" -> registry.command(a, action, body);
            case "seal.apply" -> apply(a, body);
            case "seal.decide", "seal.execute", "seal.return" -> advance(a, action, body);
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        };
        return Map.of("id", id);
    }

    private String apply(Actor a, JsonNode body) {
        fields(body, "sealId", "title", "body", "mode", "count", "purchaseId", "dueAt");
        String sealId = Inputs.text(body, "sealId", 96);
        String title = text(body, "title", 80, false), source = text(body, "body", 2000, false);
        String mode = Inputs.text(body, "mode", 16);
        int count = Inputs.number(body, "count", 1, 5);
        if (!Set.of("ELECTRONIC", "ONSITE", "LOAN").contains(mode)
                || ("ELECTRONIC".equals(mode) && count != 1)
                || (!"LOAN".equals(mode) && body.hasNonNull("dueAt"))) throw invalid();
        String purchase = body.hasNonNull("purchaseId") ? Inputs.text(body, "purchaseId", 64) : null;
        Seal seal = registry.lock(a, sealId);
        Instant created = now();
        Instant due = "LOAN".equals(mode) ? loanDue(body, created) : null;
        if (!"EMPLOYEE".equals(a.role()) || !a.deptId().equals(seal.deptId())) throw forbidden();
        if (!"ACTIVE".equals(seal.state())) throw conflict("SEAL_CHANGED");
        if (!Set.of("OFFICIAL", "DEPARTMENT").contains(seal.type())) throw conflict("SEAL_POLICY");
        if (registry.onLoan(seal.id())) throw conflict("SEAL_BUSY");
        if (!seal.canApply() || !registry.keeperCurrent(seal)) throw forbidden();
        Map<String, Actor> actors = people();
        Actor manager = actors.get(a.managerId()), keeper = actors.get(seal.keeperId());
        boolean needsDirector = doubleReview(seal.type(), mode);
        if (manager == null || keeper == null) throw conflict("SEAL_POLICY");
        Actor director = needsDirector ? actors.get(manager.managerId()) : null;
        if (needsDirector && director == null) throw conflict("SEAL_POLICY");
        var participants = new HashSet<String>();
        for (Actor party : List.of(a, manager, keeper)) {
            if (!participants.add(party.personId())) throw forbidden();
        }
        if (director != null && !participants.add(director.personId())) throw forbidden();
        Form f = new Form("SE-" + UUID.randomUUID(), seal.id(), seal.name(), seal.type(), seal.version(),
            seal.entityId(), seal.branchId(), seal.deptId(), a.deptName(), Seat.of(a), a.name(),
            Seat.of(manager), director == null ? null : Seat.of(director), Seat.of(keeper),
            title, source, permit.digest(source), mode, count, purchase, created, due);
        if (!authorized(f, seal, actors)) throw conflict("SEAL_POLICY");
        if (!purchaseValid(f, true)) throw forbidden();
        String snapshot = snapshot(f);
        db.update("""
            INSERT INTO seal_request (
                id,seal_id,seal_name,seal_type,seal_version,entity_id,branch_id,dept_id,dept_name,
                applicant_id,applicant_person,applicant_name,manager_id,manager_person,
                director_id,director_person,keeper_id,keeper_person,
                title,source_text,content_digest,snapshot_digest,use_mode,copies,purchase_id,
                created_at,due_at,stage,route)
            VALUES (?,?,?,?,?,?,?,?,?, ?,?,?,?,?, ?,?,?,?, ?,?,?,?,?,?,?, ?,?,'PENDING','MANAGER')
            """, f.id, f.sealId, f.sealName, f.sealType, f.version, f.entity, f.branch, f.dept,
            f.deptName, f.owner.id, f.owner.person, f.applicant, f.manager.id, f.manager.person,
            f.director == null ? null : f.director.id, f.director == null ? null : f.director.person,
            f.keeper.id, f.keeper.person, f.title, f.body, f.digest, snapshot, f.mode,
            f.copies, f.purchase, f.created, f.due);
        journal.append(a, f.sealId, f.id, "APPLY", "digest=" + f.digest + ";snapshot=" + snapshot);
        return f.id;
    }

    private String advance(Actor a, String action, JsonNode body) {
        String id = Inputs.text(body, "id", 64);
        // The first lookup is a hint, never an authorization result. All state transitions
        // lock the catalogue row first, then re-read the request under the same transaction.
        String sealId = db.query("SELECT seal_id FROM seal_request WHERE id=?",
            (rs, n) -> rs.getString(1), id).stream().findFirst().orElseThrow(SealService::forbidden);
        Seal seal = registry.lock(a, sealId);
        Row r = db.query("SELECT * FROM seal_request WHERE id=? AND seal_id=? FOR UPDATE", ROW,
            id, sealId).stream().findFirst().orElseThrow(SealService::forbidden);
        if (!scope(r.f, seal)) throw forbidden();
        switch (action) {
            case "seal.decide" -> decide(a, seal, r, body);
            case "seal.execute" -> execute(a, seal, r, body);
            case "seal.return" -> checkin(a, seal, r, body);
            default -> throw invalid();
        }
        return id;
    }

    private void verify(Form f, Seal seal, Row r) {
        if (!live(f, seal)) throw conflict("SEAL_CHANGED");
        if (!intact(r)) throw conflict("SEAL_MISMATCH");
        if (!authorized(f, seal, people()) || !purchaseValid(f, true)) throw conflict("SEAL_POLICY");
    }

    private void decide(Actor a, Seal seal, Row r, JsonNode json) {
        fields(json, "id", "decision");
        Form f = r.f;
        String decision = Inputs.text(json, "decision", 12);
        if (decision.equals("WITHDRAW")) {
            if (!f.owner.is(a) || !a.deptId().equals(f.dept)) throw forbidden();
            changed(db.update("""
                UPDATE seal_request SET stage='WITHDRAWN',route='DONE',permit_cipher=NULL
                WHERE id=? AND stage IN ('PENDING','READY')
                """, f.id));
            journal.append(a, f.sealId, f.id, "WITHDRAW", "digest=" + f.digest);
            return;
        }
        if (!Set.of("APPROVE", "REJECT").contains(decision)) throw invalid();
        boolean manager = f.manager.is(a) && a.role().equals("MANAGER") && a.deptId().equals(f.dept);
        boolean director = f.director != null && f.director.is(a) && a.role().equals("DIRECTOR");
        if ((!manager && !director) || a.personId().equals(f.owner.person)
                || a.personId().equals(f.keeper.person)) throw forbidden();
        if (!r.stage.equals("PENDING")) throw conflict("CONFLICT");
        if (!r.route.equals(manager ? "MANAGER" : "DIRECTOR")) throw forbidden();
        verify(f, seal, r);
        if (manager ? r.managerVote != null : !"APPROVE".equals(r.managerVote) || r.directorVote != null) {
            throw conflict("CONFLICT");
        }
        Instant now = now();
        if (due(f.due, now)) throw conflict("SEAL_EXPIRED");
        boolean rejected = decision.equals("REJECT");
        boolean next = !rejected && manager && f.director != null;
        String stage = rejected ? "REJECTED" : next ? "PENDING" : "READY";
        String route = next ? "DIRECTOR" : "DONE";
        Instant approved = null, expires = null;
        String cipher = null;
        if (stage.equals("READY")) {
            approved = now;
            expires = now.plus(Duration.ofMinutes(15));
            if (f.due != null && f.due.isBefore(expires)) expires = f.due;
            cipher = permit.issue(binding(r.snapshot, approved, expires));
        }
        changed(db.update("""
            UPDATE seal_request SET stage=?,route=?,manager_vote=?,director_vote=?,
                approved_at=?,expires_at=?,permit_cipher=?
            WHERE id=? AND stage='PENDING' AND route=?
            """, stage, route, manager ? decision : r.managerVote, director ? decision : null,
            approved, expires, cipher, f.id, r.route));
        journal.append(a, f.sealId, f.id, decision, "route=" + r.route + ";stage=" + stage
            + ";digest=" + f.digest + ";snapshot=" + r.snapshot);
    }

    private void requireKeeper(Actor a, Form f, Seal seal) {
        if (!f.keeper.is(a) || !f.dept.equals(a.deptId()) || f.owner.person.equals(a.personId())
                || !registry.keeperCurrent(seal)) throw forbidden();
        if (!live(f, seal)) throw conflict("SEAL_CHANGED");
    }

    private void execute(Actor a, Seal seal, Row r, JsonNode body) {
        Form f = r.f;
        requireKeeper(a, f, seal);
        if (!"READY".equals(r.stage)) throw conflict("CONFLICT");
        verify(f, seal, r);
        if (registry.onLoan(f.sealId)) throw conflict("SEAL_BUSY");
        boolean electronic = f.mode.equals("ELECTRONIC");
        boolean loan = f.mode.equals("LOAN");
        if (electronic) fields(body, "id");
        else if (loan) fields(body, "id", "beforeText");
        else fields(body, "id", "beforeText", "afterText", "actualCount");
        if (!electronic && !f.body.equals(text(body, "beforeText", 2000, true))) {
            throw conflict("SEAL_MISMATCH");
        }
        String after = electronic || loan ? null : text(body, "afterText", 2000, true);
        Integer actual = null;
        if (!loan) actual = electronic ? 1 : Inputs.number(body, "actualCount", 0, 99);
        String afterDigest = after == null ? null : permit.digest(after);
        String stage = loan ? "LOANED" : electronic || matches(f, after, actual) ? "ARCHIVED" : "FLAGGED";
        Instant now = now();
        if (r.approved == null || now.isBefore(r.approved) || due(r.expires, now) || due(f.due, now)) {
            throw conflict("SEAL_EXPIRED");
        }
        if (!validPermit(r)) throw conflict("SEAL_TOKEN");
        if (loan) registry.checkout(f.sealId, f.id);
        changed(db.update("""
            UPDATE seal_request SET stage=?,permit_cipher=NULL,executed_at=?,actual_count=?,after_digest=?
            WHERE id=? AND stage='READY' AND permit_cipher IS NOT NULL AND expires_at>?
            """, stage, now, actual, afterDigest, f.id, now));
        journal.append(a, f.sealId, f.id, "EXECUTE", evidence(f, stage, electronic ? null : f.digest,
            afterDigest, actual, false));
        if (stage.equals("FLAGGED")) flag(seal, f, after, actual, now);
    }

    private void checkin(Actor a, Seal seal, Row r, JsonNode body) {
        fields(body, "id", "afterText", "actualCount");
        Form f = r.f;
        requireKeeper(a, f, seal);
        if (!"LOANED".equals(r.stage) || !"LOAN".equals(f.mode)) throw conflict("CONFLICT");
        if (!intact(r)) throw conflict("SEAL_MISMATCH");
        // An expired permit or a departed borrower must not strand a physical seal outside.
        String after = text(body, "afterText", 2000, true);
        int actual = Inputs.number(body, "actualCount", 0, 99);
        String afterDigest = permit.digest(after);
        String stage = matches(f, after, actual) ? "ARCHIVED" : "FLAGGED";
        Instant at = now();
        registry.checkin(f.sealId, f.id);
        changed(db.update("""
            UPDATE seal_request SET stage=?,returned_at=?,actual_count=?,after_digest=?
            WHERE id=? AND stage='LOANED'
            """, stage, at, actual, afterDigest, f.id));
        journal.append(a, f.sealId, f.id, "RETURN", evidence(f, stage, null, afterDigest, actual, due(f.due, at)));
        if (stage.equals("FLAGGED")) flag(seal, f, after, actual, at);
    }

    private void flag(Seal seal, Form f, String observed, int actual, Instant at) {
        registry.suspendOnDiscrepancy(seal);
        db.update("INSERT INTO seal_discrepancy(request_id,observed_text,actual_count) VALUES(?,?,?)",
            f.id, observed, actual);
        String alert = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO oa_audit(event_id,request_id,event_type,object_id,outcome,created_at)
            VALUES(?,?,'SEAL_DISCREPANCY',?,'SUSPENDED',?)
            """,alert,alert,f.id,at);
        db.update("INSERT INTO oa_outbox(id,created_at) VALUES(?,?)",alert,at);
        journal.systemEvent(f.sealId,f.id,"SEAL_AUTO_SUSPENDED","v"+(seal.version()+1));
    }

    private static boolean matches(Form f, String after, int actual) {
        return f.body.equals(after) && f.copies == actual;
    }
    private static String evidence(Form f, String stage, String before, String after, Integer actual, boolean overdue) {
        return "stage=" + stage + ";mode=" + f.mode + ";digest=" + f.digest
            + ";beforeDigest=" + Objects.toString(before, "-") + ";afterDigest=" + Objects.toString(after, "-")
            + ";expected=" + f.copies + ";actual=" + Objects.toString(actual, "-") + ";overdue=" + overdue;
    }
}
