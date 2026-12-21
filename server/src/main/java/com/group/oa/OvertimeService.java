package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OvertimeService {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;
    private final OvertimeRules rules;
    private final OvertimeLedger ledger;

    public OvertimeService(JdbcTemplate db, Directory directory, Clock clock,
                           OvertimeRules rules, OvertimeLedger ledger) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
        this.rules = rules;
        this.ledger = ledger;
    }

    private record Scope(String entity, String branch) {}
    private record Seat(String id, String person, String number, String dept, String role) {
        static Seat of(Actor a) {
            return a == null ? null : new Seat(a.assignmentId(), a.personId(), a.empNo(), a.deptId(), a.role());
        }
        boolean matches(Actor a) { return equals(of(a)); }
    }
    private record Staff(Map<String,Actor> seats, Map<String,Scope> depts) {}
    private record Route(Seat worker, Scope scope, Seat manager, Seat director) {}
    private record Draft(String id, Actor worker, Route route, OvertimeRules.Plan plan) {}
    private record Request(String id, Route route, String name, String deptName, String mode, String reason,
        String source, Instant start, Instant end, Instant created, int requested, int verified,
        boolean comp, boolean pay, List<String> planFlags, List<String> checkFlags, String stage,
        String progress, String managerVote, String directorVote) {
        boolean pending() { return "PENDING".equals(stage); }
        boolean batch() { return "BATCH".equals(mode); }
        boolean owner(Actor a) { return route.worker.matches(a); }
        boolean submitted(Actor a) { return batch() && route.manager.matches(a); }
        boolean deciding(Actor a) {
            Seat assigned = "MANAGER".equals(progress) ? route.manager : route.director;
            return pending() && assigned != null && assigned.matches(a) && !submitted(a)
                && !route.worker.person.equals(a.personId());
        }
        boolean voted(Actor a) {
            return (managerVote != null && route.manager != null && route.manager.matches(a))
                || (directorVote != null && route.director != null && route.director.matches(a));
        }
        boolean mayVerify() {
            return "WAIT_VERIFY".equals(stage) || ("REVIEW".equals(stage) && verified == 0);
        }
    }

    public record RecordView(String id, String name, String deptName, String reason, String start, String end,
        String mode, String stage, String progress, int requestedMinutes, int verifiedMinutes,
        List<String> flags, String period, String sourceId, boolean canVerify, boolean canReview,
        boolean canSettle, boolean canComp, boolean canPay, List<OvertimeRules.Part> parts) {}

    private static Seat supervisor(ResultSet rs, String prefix, String dept) throws SQLException {
        String id = rs.getString(prefix + "_id");
        return id == null ? null : new Seat(id, rs.getString(prefix + "_person"),
            rs.getString(prefix + "_emp_no"), dept, prefix.toUpperCase(Locale.ROOT));
    }
    private static Instant instant(ResultSet rs, String name) throws SQLException {
        return rs.getObject(name, OffsetDateTime.class).toInstant();
    }
    private static List<String> flags(String value) {
        return value.isEmpty() ? List.of() : List.of(value.split(","));
    }
    private static final RowMapper<Request> REQUEST = (rs, n) -> {
        String dept = rs.getString("dept_id");
        Seat worker = new Seat(rs.getString("assignment_id"), rs.getString("person_id"),
            rs.getString("emp_no"), dept, rs.getString("worker_role"));
        Route route = new Route(worker, new Scope(rs.getString("entity_id"), rs.getString("branch_id")),
            supervisor(rs, "manager", dept), supervisor(rs, "director", rs.getString("director_dept")));
        return new Request(rs.getString("id"), route, rs.getString("worker_name"), rs.getString("dept_name"),
            rs.getString("mode"), rs.getString("reason"), rs.getString("source_id"),
            instant(rs, "start_at"), instant(rs, "end_at"), instant(rs, "created_at"),
            rs.getInt("requested_minutes"), rs.getInt("verified_minutes"), rs.getBoolean("can_comp"),
            rs.getBoolean("can_pay"), flags(rs.getString("plan_flags")), flags(rs.getString("check_flags")),
            rs.getString("stage"), rs.getString("progress"), rs.getString("manager_vote"),
            rs.getString("director_vote"));
    };

    private static ApiError invalid() { return new ApiError(400, "INVALID_INPUT"); }
    private static ApiError forbidden() { return new ApiError(403, "FORBIDDEN"); }
    private static ApiError conflict(String code) { return new ApiError(409, code); }
    private static void changed(int count) {
        if (count != 1) throw conflict("CONFLICT");
    }
    private static void fields(JsonNode body, String... names) {
        if (!body.isObject() || body.size() != names.length) throw invalid();
        for (String name : names) if (!body.has(name)) throw invalid();
    }
    private static Instant when(JsonNode body, String key) {
        try {
            var instant = OffsetDateTime.parse(Inputs.text(body, key, 48)).toInstant();
            if (instant.getNano() != 0 || instant.getEpochSecond() % 60 != 0) throw invalid();
            return instant;
        } catch (DateTimeParseException badTime) {
            throw invalid();
        }
    }
    private Actor current(Actor actor) {
        Actor a = directory.require(actor.assignmentId());
        if (!Seat.of(actor).matches(a) || !Set.of("EMPLOYEE","MANAGER","DIRECTOR","HR").contains(a.role())) {
            throw forbidden();
        }
        return a;
    }
    private Staff staff() {
        Map<String,Scope> scopes = new HashMap<>();
        db.query("SELECT id,entity_id,branch_id FROM oa_dept", rs -> {
            scopes.put(rs.getString(1), new Scope(rs.getString(2), rs.getString(3)));
        });
        return new Staff(directory.active().stream().collect(Collectors.toMap(Actor::assignmentId, a -> a)), scopes);
    }

    // A reporting edge alone never authorizes a cross-entity reviewer. Compare the live route
    // with the original seat, person, employment number and scope at each pending decision.
    private Route route(Actor worker, boolean escalate, Staff staff) {
        if (worker == null) return null;
        Scope scope = staff.depts.get(worker.deptId());
        if (scope == null) return null;
        Actor manager = null, director = null;
        if ("EMPLOYEE".equals(worker.role())) {
            manager = staff.seats.get(worker.managerId());
            if (manager == null || !"MANAGER".equals(manager.role()) || !worker.deptId().equals(manager.deptId())
                    || worker.personId().equals(manager.personId())) return null;
        } else if (!"MANAGER".equals(worker.role())) return null;
        if (escalate || manager == null) {
            director = staff.seats.get((manager == null ? worker : manager).managerId());
            if (director == null || !"DIRECTOR".equals(director.role())
                    || !scope.equals(staff.depts.get(director.deptId()))
                    || director.personId().equals(worker.personId())
                    || (manager != null && director.personId().equals(manager.personId()))) return null;
        }
        return new Route(Seat.of(worker), scope, Seat.of(manager), Seat.of(director));
    }
    private boolean sameRoute(Request r, Staff staff) {
        return r.route.equals(route(staff.seats.get(r.route.worker.id), r.route.director != null, staff));
    }
    private Actor worker(Request r, Staff staff) {
        Actor worker = staff.seats.get(r.route.worker.id);
        if (!r.route.worker.matches(worker) || !r.route.scope.equals(staff.depts.get(r.route.worker.dept))) {
            throw conflict("OT_ROUTE");
        }
        return worker;
    }
    private Optional<Scope> reviewScope(Actor a, Staff staff) {
        Scope scope = staff.depts.get(a.deptId());
        if (!"HR".equals(a.role()) || scope == null || db.queryForObject("""
            SELECT COUNT(*) FROM ot_reviewer WHERE assignment_id=? AND person_id=? AND emp_no=?
                AND dept_id=? AND entity_id=? AND branch_id=?
            """, Integer.class, a.assignmentId(), a.personId(), a.empNo(), a.deptId(),
            scope.entity, scope.branch) != 1) return Optional.empty();
        return Optional.of(scope);
    }
    private static boolean independent(Actor a, Request r) {
        String p = a.personId();
        return !p.equals(r.route.worker.person)
            && (r.route.manager == null || !p.equals(r.route.manager.person))
            && (r.route.director == null || !p.equals(r.route.director.person));
    }

    private void lock(String person) {
        if (db.queryForList("SELECT person_id FROM time_account WHERE person_id=? FOR UPDATE",
                String.class, person).isEmpty()) throw conflict("OT_ROUTE");
    }
    private Request locked(String id) {
        // First lookup locates the immutable person lock. Never authorize using this hint.
        String person = db.queryForList("SELECT person_id FROM ot_request WHERE id=?", String.class, id)
            .stream().findFirst().orElseThrow(OvertimeService::forbidden);
        lock(person);
        return db.query("SELECT * FROM ot_request WHERE id=? AND person_id=? FOR UPDATE", REQUEST, id, person)
            .stream().findFirst().orElseThrow(OvertimeService::forbidden);
    }

    @Transactional
    public Object command(Actor actor, String action, JsonNode body) {
        Actor a = current(actor);
        if ("HR".equals(a.role()) != "overtime.review".equals(action)) throw forbidden();
        switch (action) {
            case "overtime.apply" -> { return apply(a, body); }
            case "overtime.close" -> {
                fields(body, "period");
                return ledger.close(a, body);
            }
            case "overtime.decide" -> fields(body, "id", "decision");
            case "overtime.verify" -> fields(body, "id");
            case "overtime.review" -> fields(body, "id", "decision", "reason");
            case "overtime.settle" -> fields(body, "id", "destination");
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        }
        Request r = locked(Inputs.text(body, "id", 96));
        Staff staff = staff();
        a = current(a);
        switch (action) {
            case "overtime.decide" -> decide(a, r, staff, Inputs.text(body, "decision", 12));
            case "overtime.review" -> review(a, r, staff, body);
            case "overtime.verify" -> {
                if (!r.owner(a)) throw forbidden();
                verify(r, worker(r, staff), a.assignmentId());
            }
            case "overtime.settle" -> {
                if (!r.owner(a)) throw forbidden();
                if (!"READY".equals(r.stage)) throw conflict("CONFLICT");
                String destination = Inputs.text(body, "destination", 8);
                if (!Set.of("COMP", "PAY").contains(destination)) throw invalid();
                if ("COMP".equals(destination) ? !r.comp : !r.pay) throw conflict("OT_DESTINATION");
                if (r.verified <= 0 || r.verified > r.requested) throw conflict("OT_EVIDENCE");
                ledger.settle(r.id, worker(r, staff), destination, r.verified);
            }
            default -> throw invalid();
        }
        return Map.of("id", r.id);
    }

    private Map<String,Object> apply(Actor a, JsonNode body) {
        String mode = Inputs.text(body, "mode", 16);
        boolean batch = "BATCH".equals(mode), emergency = "EMERGENCY".equals(mode);
        switch (mode) {
            case "PLAN" -> fields(body, "mode", "start", "end", "reason");
            case "EMERGENCY" -> fields(body, "mode", "start", "end", "reason", "sourceId");
            case "BATCH" -> fields(body, "mode", "start", "end", "reason", "seats");
            default -> throw invalid();
        }
        String reason = Inputs.text(body, "reason", 500);
        String source = emergency ? Inputs.text(body, "sourceId", 96) : null;
        Instant start = when(body, "start"), end = when(body, "end");
        if (!end.isAfter(start)) throw invalid();
        Map<String,Actor> people = new TreeMap<>();
        if (batch) {
            if (!"MANAGER".equals(a.role())) throw forbidden();
            JsonNode selected = body.get("seats");
            if (!selected.isArray() || selected.isEmpty() || selected.size() > 30) throw invalid();
            for (JsonNode item : selected) {
                if (!item.isTextual() || item.textValue().isBlank() || item.textValue().length() > 96) throw invalid();
                Actor target = directory.require(item.textValue());
                if (!member(a, target)) throw forbidden();
                if (people.put(target.personId(), target) != null) throw invalid();
            }
        } else {
            if (!Set.of("EMPLOYEE", "MANAGER").contains(a.role())) throw forbidden();
            people.put(a.personId(), a);
        }
        people.keySet().forEach(this::lock);
        a = current(a);
        Staff staff = staff();
        Instant now = clock.instant();
        if (emergency ? end.isAfter(now) || end.isBefore(now.minus(Duration.ofHours(72))) : !start.isAfter(now)) {
            throw conflict("OT_TIME");
        }
        List<Draft> drafts = new ArrayList<>();
        for (Actor original : people.values()) {
            Actor worker = current(original);
            if (batch && !member(a, worker)) throw forbidden();
            if (emergency) {
                ledger.requireSource(worker, source, start, end);
                if (db.queryForObject("SELECT COUNT(*) FROM ot_source_hold WHERE person_id=? AND source_id=?",
                        Integer.class, worker.personId(), source) != 0) throw conflict("OT_SOURCE");
            }
            var plan = rules.plan(worker, start, end);
            Route route = route(worker, batch || emergency || plan.flags().contains("HOLIDAY"), staff);
            if (route == null) throw conflict("OT_ROUTE");
            drafts.add(new Draft("OT-" + UUID.randomUUID(), worker, route, plan));
        }
        String batchId = batch ? "OTB-" + UUID.randomUUID() : null;
        // Complete each lock class for the whole batch before moving to the next one.
        for (Draft d : drafts) {
            Seat m = d.route.manager, v = d.route.director;
            db.update("""
                INSERT INTO ot_request(id,batch_id,person_id,assignment_id,emp_no,worker_name,worker_role,
                    dept_id,dept_name,entity_id,branch_id,manager_id,manager_person,manager_emp_no,
                    director_id,director_person,director_emp_no,director_dept,mode,reason,source_id,
                    start_at,end_at,created_at,requested_minutes,can_comp,can_pay,plan_flags,stage,progress)
                VALUES (?,?,?,?,?,?,?, ?,?,?,?, ?,?,?, ?,?,?,?, ?,?,?, ?,?,?, ?,?,?,?, 'PENDING',?)
                """, d.id, batchId, d.worker.personId(), d.worker.assignmentId(), d.worker.empNo(),
                d.worker.name(), d.worker.role(), d.worker.deptId(), d.worker.deptName(), d.route.scope.entity,
                d.route.scope.branch, m == null ? null : m.id, m == null ? null : m.person, m == null ? null : m.number,
                v == null ? null : v.id, v == null ? null : v.person, v == null ? null : v.number, v == null ? null : v.dept,
                mode, reason, source, start, end, now, d.plan.minutes(), d.plan.canComp(), d.plan.canPay(),
                String.join(",", d.plan.flags()), batch || m == null ? "DIRECTOR" : "MANAGER");
            if (emergency) db.update("INSERT INTO ot_source_hold(person_id,source_id,request_id) VALUES (?,?,?)",
                d.worker.personId(), source, d.id);
        }
        for (Draft d : drafts) rules.reserve(d.id, d.worker, d.plan);
        for (Draft d : drafts) ledger.hold(d.id, d.worker.deptId(), d.plan.minutes());
        return batch ? Map.of("id", batchId, "ids", drafts.stream().map(Draft::id).toList())
            : Map.of("id", drafts.get(0).id);
    }

    private static boolean member(Actor manager, Actor worker) {
        return "MANAGER".equals(manager.role()) && "EMPLOYEE".equals(worker.role())
            && manager.assignmentId().equals(worker.managerId()) && manager.deptId().equals(worker.deptId())
            && !manager.personId().equals(worker.personId());
    }

    private void decide(Actor a, Request r, Staff staff, String decision) {
        if (!Set.of("APPROVE","REJECT","WITHDRAW").contains(decision)) throw invalid();
        if ("WITHDRAW".equals(decision)) {
            // The original worker can release a stranded request even if their manager has left.
            if (!r.owner(a) && !(r.submitted(a) && sameRoute(r, staff))) throw forbidden();
            worker(r, staff);
            changed(db.update("""
                UPDATE ot_request SET stage='WITHDRAWN',withdrawn_by=?,withdrawn_at=?
                WHERE id=? AND stage='PENDING'
                """, a.assignmentId(), clock.instant(), r.id));
            release(r);
            return;
        }
        if (!r.pending() && r.voted(a)) throw conflict("CONFLICT");
        if (!r.deciding(a)) throw forbidden();
        if (!sameRoute(r, staff)) throw conflict("OT_ROUTE");
        boolean first = "MANAGER".equals(r.progress);
        if ((first && r.managerVote != null) || (!first && (r.directorVote != null
                || (!r.batch() && r.route.manager != null && !"APPROVE".equals(r.managerVote))))) {
            throw conflict("CONFLICT");
        }
        boolean reject = "REJECT".equals(decision);
        Instant now = clock.instant();
        if (!reject) {
            if (r.source != null) recheckResponse(r, worker(r, staff));
            else if (!r.start.isAfter(now)) throw conflict("OT_TIME");
        }
        boolean next = !reject && first && r.route.director != null;
        String stage = reject ? "REJECTED" : next ? "PENDING" : "WAIT_VERIFY";
        if (first) {
            changed(db.update("""
                UPDATE ot_request SET stage=?,progress=?,manager_vote=?,manager_at=?
                WHERE id=? AND stage='PENDING' AND progress='MANAGER' AND manager_vote IS NULL
                """, stage, next ? "DIRECTOR" : "MANAGER", decision, now, r.id));
        } else {
            changed(db.update("""
                UPDATE ot_request SET stage=?,director_vote=?,director_at=?
                WHERE id=? AND stage='PENDING' AND progress='DIRECTOR' AND director_vote IS NULL
                """, stage, decision, now, r.id));
        }
        if (reject) release(r);
    }

    private void recheckResponse(Request r, Actor worker) {
        // The 72-hour limit governs submission. A delayed vote must still verify the
        // original participation, incident status and reservation under the request lock.
        var confirmed = db.queryForList("""
            SELECT h.request_id FROM ot_source_hold h
            JOIN ot_response s ON s.incident_id=h.source_id AND s.person_id=h.person_id
            JOIN collab_incident i ON i.id=s.incident_id
            WHERE h.request_id=? AND h.person_id=? AND h.source_id=? AND s.assignment_id=?
              AND i.p0 AND i.category IN ('OA','VPN') AND i.state='RESOLVED'
              AND s.start_at>=i.created_at AND s.end_at<=i.updated_at
              AND s.start_at<=? AND s.end_at>=? AND s.end_at<=? FOR UPDATE
            """, String.class, r.id, worker.personId(), r.source, worker.assignmentId(), r.start, r.end, r.created);
        if (confirmed.size() != 1) throw conflict("OT_SOURCE");
    }

    private void release(Request r) {
        if (r.source != null) changed(db.update("""
            DELETE FROM ot_source_hold WHERE request_id=? AND person_id=? AND source_id=?
            """, r.id, r.route.worker.person, r.source));
        rules.release(r.id);
        ledger.release(r.id);
    }

    private void verify(Request r, Actor worker, String checkedBy) {
        if (!r.mayVerify()) throw conflict("CONFLICT");
        Instant now = clock.instant();
        if (r.end.isAfter(now)) throw conflict("OT_NOT_DUE");
        OvertimeRules.Check observation = rules.verify(r.id, worker, r.start, r.end);
        int minutes = observation.minutes();
        if (minutes < 0 || minutes > r.requested) throw conflict("OT_EVIDENCE");
        var flags = new LinkedHashSet<>(observation.flags());
        if (minutes != r.requested && flags.isEmpty()) flags.add(minutes == 0 ? "NO_OVERLAP" : "PARTIAL_PUNCH");
        db.update("""
            INSERT INTO ot_check_history(id,request_id,checked_at,checked_by,observed_minutes,flags)
            VALUES (?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), r.id, now, checkedBy, minutes, String.join(",", flags));
        // A corrected punch never silently closes an exception that has reached the independent reviewer.
        boolean exception = !flags.isEmpty() || "REVIEW".equals(r.stage);
        if (!exception) rules.confirm(r.id);
        changed(db.update("""
            UPDATE ot_request SET stage=?,verified_minutes=?,check_flags=?
            WHERE id=? AND stage=? AND verified_minutes=?
            """, exception ? "REVIEW" : "READY", minutes, String.join(",", flags), r.id, r.stage, r.verified));
    }

    private void review(Actor a, Request r, Staff staff, JsonNode body) {
        if (reviewScope(a, staff).filter(r.route.scope::equals).isEmpty() || !independent(a, r)) throw forbidden();
        if (!"REVIEW".equals(r.stage)) throw forbidden();
        String decision = Inputs.text(body, "decision", 8);
        String reason = Inputs.text(body, "reason", 500);
        if (!Set.of("ACCEPT", "VOID").contains(decision)) throw invalid();
        boolean accept = "ACCEPT".equals(decision);
        if (accept) {
            worker(r, staff);
            if (r.verified <= 0 || r.verified > r.requested) throw conflict("OT_EVIDENCE");
            // Confirm the saved observation, not client-supplied time or a newly changed interval.
            rules.confirm(r.id);
            int confirmed = rules.parts(r.id).stream().mapToInt(OvertimeRules.Part::minutes).sum();
            if (confirmed != r.verified) throw conflict("OT_EVIDENCE");
        } else {
            release(r);
        }
        changed(db.update("""
            UPDATE ot_request SET stage=?,reviewer_id=?,reviewer_person=?,reviewer_emp_no=?,
                review_decision=?,review_reason=?,reviewed_at=?
            WHERE id=? AND stage='REVIEW' AND review_decision IS NULL
            """, accept ? "READY" : "VOID", a.assignmentId(), a.personId(), a.empNo(),
            decision, reason, clock.instant(), r.id));
    }

    // A scheduler candidate is just a hint. Two schedulers and a manual check may race on this list.
    List<String> due(int limit) {
        if (limit < 1) return List.of();
        return db.queryForList("""
            SELECT r.id FROM ot_request r JOIN oa_assignment a ON a.id=r.assignment_id
              JOIN oa_person p ON p.id=a.person_id JOIN oa_dept d ON d.id=a.dept_id
            WHERE r.stage='WAIT_VERIFY' AND r.end_at<=? AND a.active AND p.active
              AND p.id=r.person_id AND p.emp_no=r.emp_no AND a.dept_id=r.dept_id
              AND a.role_code=r.worker_role AND r.entity_id=d.entity_id AND r.branch_id=d.branch_id
            ORDER BY r.end_at,r.id LIMIT ?
            """, String.class, clock.instant(), Math.min(limit, 500));
    }

    @Transactional
    public boolean automatic(String id) {
        Request r = locked(id);
        if (!"WAIT_VERIFY".equals(r.stage) || r.end.isAfter(clock.instant())) return false;
        verify(r, worker(r, staff()), null);
        return true;
    }

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private Task task(Actor a, Request r, boolean canDecide, ZoneId zone) {
        boolean mine = r.owner(a) || r.submitted(a);
        String state = switch (r.stage) {
            case "PENDING", "WITHDRAWN", "REJECTED" -> r.stage;
            default -> "APPROVED";
        };
        String window = WHEN.format(r.start.atZone(zone)) + " – " + WHEN.format(r.end.atZone(zone));
        return new Task(r.id, "OVERTIME", r.reason, r.name, r.deptName, window + " · " + r.requested + " min",
            r.created.toString(), state, canDecide, mine && r.pending(), r.progress, mine);
    }

    private List<RecordView> records(Actor a, Staff staff, ZoneId zone, List<Task> tasks) {
        boolean hr = "HR".equals(a.role());
        List<Request> rows;
        if (hr) {
            // Revoking overtime review must not disable unrelated HR duties.
            Optional<Scope> scope = reviewScope(a, staff);
            if (scope.isEmpty()) return List.of();
            Scope access = scope.get();
            rows = db.query("""
                SELECT * FROM ot_request WHERE entity_id=? AND branch_id=? AND stage='REVIEW'
                ORDER BY end_at,id
                """, REQUEST, access.entity, access.branch);
        } else {
            String seat = a.assignmentId();
            rows = db.query("""
                SELECT * FROM ot_request WHERE assignment_id=? OR manager_id=? OR director_id=?
                ORDER BY created_at DESC,id
                """, REQUEST, seat, seat, seat);
        }
        List<RecordView> output = new ArrayList<>();
        Instant now = clock.instant();
        for (Request r : rows) {
            boolean owner = r.owner(a) && r.route.scope.equals(staff.depts.get(a.deptId()));
            if (hr) {
                if (!independent(a, r)) continue;
            } else {
                boolean review = r.deciding(a);
                if (!owner && (!(review || r.submitted(a) || r.voted(a)) || !sameRoute(r, staff))) continue;
                tasks.add(task(a, r, review, zone));
            }
            boolean verify = owner && r.mayVerify() && !r.end.isAfter(now);
            boolean settle = owner && "READY".equals(r.stage) && r.verified > 0;
            var allFlags = new LinkedHashSet<>(r.planFlags);
            allFlags.addAll(r.checkFlags);
            output.add(new RecordView(r.id, r.name, r.deptName, hr ? "" : r.reason,
                r.start.toString(), r.end.toString(), r.mode, r.stage, r.progress, r.requested, r.verified,
                List.copyOf(allFlags), owner ? ledger.period(r.id) : null, hr ? null : r.source,
                verify, hr, settle, !hr && r.comp, !hr && r.pay, rules.parts(r.id)));
        }
        return output;
    }

    public Map<String,Object> workspace(Actor actor, List<Task> tasks) {
        Actor a = current(actor);
        Staff staff = staff();
        boolean hr = "HR".equals(a.role());
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        int monthCap = 0;
        if (!hr) {
            try {
                zone = rules.zone(a);
                monthCap = rules.monthCap(a);
            } catch (ApiError e) {
                // Missing policy data disables new applications without taking down the shared workspace.
                if (!"OT_POLICY".equals(e.code())) throw e;
            }
        }
        boolean apply = monthCap > 0 && route(a, false, staff) != null && rules.allowsApplication(a);
        List<Map<String,String>> members = "MANAGER".equals(a.role()) && apply
            ? staff.seats.values().stream().filter(person -> member(a, person) && rules.allowsApplication(person))
                .sorted(Comparator.comparing(Actor::assignmentId))
                .map(person -> Map.of("id", person.assignmentId(), "name", person.name())).toList() : List.of();
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("zone", zone.getId());
        result.put("today", clock.instant().atZone(zone).toLocalDate().toString());
        result.put("openPeriod", ledger.openPeriod());
        result.put("canClose", !hr && ledger.canClose(a));
        result.put("canApply", apply);
        result.put("members", members);
        result.put("sources", apply ? ledger.sources(a) : List.of());
        result.put("monthMinutes", monthCap > 0 ? rules.monthMinutes(a.personId(), zone) : 0);
        result.put("monthCap", monthCap);
        result.put("compMinutes", hr ? 0 : ledger.compMinutes(a.personId()));
        result.put("records", records(a, staff, zone, tasks));
        return result;
    }
}
