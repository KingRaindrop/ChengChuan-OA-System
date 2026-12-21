package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class FinanceService {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int BUCKETS = 64;
    private static final int CONTROL = 1_000_000;
    private static final int COMMITTEE = 10_000_000;
    private static final int MAX_CENTS = 50_000_000;

    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;

    public FinanceService(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
    }

    private record Request(String id, String kind, String dept, String seat, String person,
                           String title, String titleKey, long cents, String project, String tail,
                           OffsetDateTime created, LocalDate day, String status, String tier,
                           String reviewer, String reviewerPerson, long reviewCents) {}

    private static final RowMapper<Request> REQUEST = (rs, n) -> new Request(
        rs.getString("id"), rs.getString("kind"), rs.getString("dept_id"),
        rs.getString("applicant"), rs.getString("applicant_person"), rs.getString("title"),
        rs.getString("title_key"), rs.getLong("amount_cents"), rs.getString("project"),
        rs.getString("invoice_tail"), rs.getObject("created_at", OffsetDateTime.class),
        rs.getObject("business_day", LocalDate.class), rs.getString("status"),
        rs.getString("review_tier"), rs.getString("reviewer"), rs.getString("reviewer_person"),
        rs.getLong("review_cents"));

    // Match the same direct links as related(), counting each commitment once (including r).
    // Keep the aggregate internal: task details and ledger postings use only the individual amount.
    private static final String REVIEW_QUERY = """
        SELECT r.*,
          CASE WHEN r.kind='PURCHASE' AND r.status='PENDING' AND r.reviewer IS NOT NULL THEN
            (SELECT SUM(other.amount_cents) FROM fin_request other
              WHERE other.kind='PURCHASE' AND other.status IN ('PENDING','APPROVED')
                AND (other.project=r.project OR other.title_key=r.title_key
                     OR (other.applicant_person=r.applicant_person AND other.business_day=r.business_day)))
          ELSE r.amount_cents END AS review_cents
        FROM fin_request r
        """;

    @Transactional
    public void seed() {
        db.update("INSERT INTO fin_budget (dept_id,limit_cents) SELECT id,? FROM oa_dept", MAX_CENTS);
        for (int i = 0; i < BUCKETS; i++) db.update("INSERT INTO fin_gate VALUES (?)", i);
        // Synthetic, person-bound grants. A seat title alone never authorizes spending.
        for (String seat : List.of("ma", "mb", "dir")) {
            Actor a = directory.require(seat);
            db.update("INSERT INTO fin_authority VALUES (?,?,?,?,?)",
                seat, a.personId(), a.role(), CONTROL - 1, "DIRECTOR".equals(a.role()) ? COMMITTEE : CONTROL);
        }
        OffsetDateTime now = now();
        create(directory.require("a2"), "PURCHASE", "交互测试设备采购", 368_000, "UX2026", now.minusMinutes(49));
        create(directory.require("a1"), "EXPENSE", "用户走访资料印制", 28_650, "OA20260185", now.minusMinutes(17));
    }

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }

    private Actor current(Actor actor) {
        Actor live = directory.require(actor.assignmentId());
        if (!actor.personId().equals(live.personId()) || !actor.deptId().equals(live.deptId())) {
            throw new ApiError(403, "FORBIDDEN");
        }
        return live;
    }

    private List<Request> visible(Actor a) {
        return db.query(REVIEW_QUERY + """
            WHERE (applicant=? AND applicant_person=? AND dept_id=?)
               OR (reviewer=? AND reviewer_person=?)
            ORDER BY created_at DESC,id
            """, REQUEST, a.assignmentId(), a.personId(), a.deptId(), a.assignmentId(), a.personId());
    }

    public Map<String, Object> view(Actor actor) {
        Actor a = current(actor);
        Map<String, Object> result = db.query("""
            SELECT limit_cents,held_cents,used_cents FROM fin_budget WHERE dept_id=?
            """, rs -> {
            // A newly created department can read its workspace before budget allocation.
            // Never create a budget here. Writes still require the atomic hold on an existing row.
            boolean configured = rs.next();
            long cap = configured ? rs.getLong(1) : 0L;
            long held = configured ? rs.getLong(2) : 0L;
            long used = configured ? rs.getLong(3) : 0L;
            Map<String, Object> values = new HashMap<>();
            values.put("budgetConfigured", configured);
            values.put("canSubmit", configured && a.managerId() != null);
            values.put("limitCents", cap);
            values.put("heldCents", held);
            values.put("usedCents", used);
            values.put("availableCents", cap - held - used);
            return values;
        }, a.deptId());
        Map<String, Object> details = new HashMap<>();
        Map<String, Actor> seats = seats();
        Map<String, Grant> grants = grants();
        for (Request r : visible(a)) {
            if (!a.assignmentId().equals(r.seat()) && !stillAssigned(r, seats, grants)) continue;
            details.put(r.id(), Map.of("amountCents", r.cents(), "project", r.project() == null ? "" : r.project(),
                "invoiceTail", r.tail() == null ? "" : r.tail()));
        }
        result.put("details", details);
        return result;
    }

    private record Grant(String person, String role, long purchaseCap, long expenseCap) {}

    private Map<String, Grant> grants() {
        Map<String, Grant> rows = new HashMap<>();
        db.query("SELECT * FROM fin_authority", rs -> {
            rows.put(rs.getString("seat_id"), new Grant(rs.getString("person_id"), rs.getString("role_code"),
                rs.getLong("purchase_cap"), rs.getLong("expense_cap")));
        });
        return rows;
    }

    private Map<String, Actor> seats() {
        return directory.active().stream().collect(Collectors.toMap(Actor::assignmentId, a -> a));
    }

    private Actor reviewer(Actor owner, boolean purchase, long amount, Map<String, Actor> seats,
                           Map<String, Grant> grants, Set<String> conflicts, String requiredRole) {
        String id = owner.managerId();
        Set<String> seen = new java.util.HashSet<>();
        while (id != null && seen.add(id)) {
            Actor candidate = seats.get(id);
            if (candidate == null) return null;
            Grant grant = grants.get(id);
            boolean withinScope = "DIRECTOR".equals(candidate.role())
                || ("MANAGER".equals(candidate.role()) && owner.deptId().equals(candidate.deptId()));
            if (withinScope && (requiredRole == null || requiredRole.equals(candidate.role()))
                    && grant != null && grant.person().equals(candidate.personId())
                    && grant.role().equals(candidate.role()) && !owner.personId().equals(candidate.personId())
                    && !conflicts.contains(candidate.personId())
                    && amount <= (purchase ? grant.purchaseCap() : grant.expenseCap())) return candidate;
            id = candidate.managerId();
        }
        return null;
    }

    private boolean stillAssigned(Request r, Map<String, Actor> seats, Map<String, Grant> grants) {
        Actor owner = seats.get(r.seat());
        if (owner == null || !r.person().equals(owner.personId()) || !r.dept().equals(owner.deptId())
                || r.reviewer() == null) return false;
        boolean purchase = "PURCHASE".equals(r.kind());
        if (purchase && r.reviewCents() >= CONTROL) return false;
        Actor expected = reviewer(owner, purchase, r.reviewCents(), seats, grants, Set.of(), r.tier());
        return expected != null && expected.assignmentId().equals(r.reviewer())
            && expected.personId().equals(r.reviewerPerson());
    }

    public List<Task> tasks(Actor actor) {
        Actor a = current(actor);
        Map<String, Actor> seats = seats();
        Map<String, Grant> grants = grants();
        List<Task> tasks = new java.util.ArrayList<>();
        for (Request r : visible(a)) {
            boolean owner = a.assignmentId().equals(r.seat());
            boolean pending = "PENDING".equals(r.status());
            boolean eligible = stillAssigned(r, seats, grants);
            if (!owner && !eligible) continue;
            Actor applicant = seats.get(r.seat());
            String progress = switch (r.status()) {
                case "APPROVED" -> "PURCHASE".equals(r.kind()) ? "FIN_COMMITTED" : "FIN_USED";
                case "REJECTED", "WITHDRAWN" -> "FIN_RELEASED";
                default -> r.reviewer() != null && !eligible ? "FIN_BLOCKED" : "FIN_" + r.tier();
            };
            tasks.add(new Task(r.id(), r.kind(), r.title(), applicant.name(), applicant.deptName(),
                String.format(Locale.US, "¥%,d.%02d", r.cents() / 100, r.cents() % 100),
                r.created().toInstant().toString(), r.status(), pending && !owner && eligible,
                pending && owner, progress, owner));
        }
        return tasks;
    }

    @Transactional
    public Object command(Actor actor, String action, JsonNode body) {
        Actor a = current(actor);
        switch (action) {
            case "finance.purchase", "finance.expense" -> {
                boolean purchase = "finance.purchase".equals(action);
                String title = Inputs.text(body, "title", 80);
                if (!body.path("amountCents").isIntegralNumber()) throw new ApiError(400, "INVALID_INPUT");
                int cents = Inputs.number(body, "amountCents", 1, MAX_CENTS);
                String key = normalize(Inputs.text(body, purchase ? "project" : "invoiceNo", 64));
                if (!key.matches(purchase ? "[A-Z0-9]{2,48}" : "[A-Z0-9]{6,64}")) {
                    throw new ApiError(400, "INVALID_INPUT");
                }
                return create(a, purchase ? "PURCHASE" : "EXPENSE", title, cents, key, now());
            }
            case "finance.decide" -> {
                String id = Inputs.text(body, "id", 64);
                String decision = Inputs.text(body, "decision", 12);
                if (!Set.of("APPROVE", "REJECT", "WITHDRAW").contains(decision)) {
                    throw new ApiError(400, "INVALID_INPUT");
                }
                return decide(a, id, decision);
            }
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        }
    }

    private String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT)
            .replaceAll("[\\p{Z}\\s_-]", "");
    }

    private void gates(String... keys) {
        Set<Integer> buckets = new TreeSet<>();
        for (String key : keys) buckets.add(Math.floorMod(key.hashCode(), BUCKETS));
        for (int bucket : buckets) {
            db.queryForObject("SELECT bucket FROM fin_gate WHERE bucket=? FOR UPDATE", Integer.class, bucket);
        }
    }

    private List<Request> related(String project, String titleKey, String person, LocalDate day) {
        gates("pr:" + project, "title:" + titleKey, "person:" + person + day);
        return db.query("""
            SELECT *, amount_cents AS review_cents FROM fin_request
            WHERE kind='PURCHASE' AND status IN ('PENDING','APPROVED')
              AND (project=? OR title_key=? OR (applicant_person=? AND business_day=?))
            ORDER BY id FOR UPDATE
            """, REQUEST, project, titleKey, person, day);
    }

    private Map<String, String> create(Actor a, String kind, String title, int cents, String key,
                                       OffsetDateTime created) {
        boolean purchase = "PURCHASE".equals(kind);
        LocalDate day = created.atZoneSameInstant(BUSINESS_ZONE).toLocalDate();
        String titleKey = normalize(title).replaceAll("[\\p{P}\\p{Cf}]", "");
        if (titleKey.isBlank() || titleKey.length() > 256) throw new ApiError(400, "INVALID_INPUT");
        if (a.managerId() == null) throw new ApiError(409, "NO_APPROVER");
        List<Request> linked = purchase ? related(key, titleKey, a.personId(), day) : List.of();
        if (!purchase) {
            gates("inv:" + key);
            if (db.queryForObject("SELECT COUNT(*) FROM fin_invoice WHERE invoice_key=?", Integer.class, key) > 0) {
                throw new ApiError(409, "INVOICE_TAKEN");
            }
        }
        long total = cents + linked.stream().mapToLong(Request::cents).sum();
        if (linked.stream().anyMatch(r -> a.personId().equals(r.reviewerPerson()))) {
            throw new ApiError(403, "FORBIDDEN");
        }
        Set<String> conflict = linked.stream().map(Request::person).collect(Collectors.toSet());
        Actor approver = reviewer(a, purchase, total, seats(), grants(), conflict, null);
        String tier;
        if (purchase && total >= CONTROL) {
            tier = total >= COMMITTEE ? "COMMITTEE" : "CONTROL";
            approver = null;
        } else {
            if (approver == null) throw new ApiError(409, "NO_APPROVER");
            tier = approver.role();
        }
        int affected = db.update("""
            UPDATE fin_budget SET held_cents=held_cents+?
             WHERE dept_id=? AND limit_cents-held_cents-used_cents>=?
            """, cents, a.deptId(), cents);
        if (affected != 1) throw new ApiError(409, "BUDGET_EXCEEDED");
        if (purchase && total >= CONTROL) {
            // Existing unsigned requests cannot retain the lower route after a split is detected.
            for (Request r : linked) {
                if (r.status().equals("PENDING") && !r.tier().equals("COMMITTEE")) {
                    db.update("""
                        UPDATE fin_request SET reviewer=NULL,reviewer_person=NULL,review_tier=?
                        WHERE id=? AND status='PENDING'
                        """, tier, r.id());
                }
            }
        }
        String id = (purchase ? "PR-" : "EX-") + UUID.randomUUID();
        db.update("""
            INSERT INTO fin_request (id,kind,dept_id,applicant,applicant_person,title,title_key,amount_cents,
                project,invoice_tail,created_at,business_day,status,review_tier,reviewer,reviewer_person)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'PENDING',?,?,?)
            """, id, kind, a.deptId(), a.assignmentId(), a.personId(), title, titleKey, cents,
            purchase ? key : null, purchase ? null : key.substring(key.length() - 4), created, day, tier,
            approver == null ? null : approver.assignmentId(), approver == null ? null : approver.personId());
        if (!purchase) {
            try {
                db.update("INSERT INTO fin_invoice (invoice_key,request_id) VALUES (?,?)", key, id);
            } catch (DuplicateKeyException duplicate) {
                throw new ApiError(409, "INVOICE_TAKEN");
            }
        }
        post(id, "HOLD", cents, created);
        return Map.of("id", id);
    }

    private void post(String id, String action, long cents, OffsetDateTime at) {
        db.update("INSERT INTO fin_entry VALUES (?,?,?,?)", id, action, cents, at);
    }

    private Map<String, String> decide(Actor a, String id, String decision) {
        // Hold the same request row that related() locks before adding another purchase.
        // Read the live aggregate only after any concurrent submitter has committed.
        if (db.queryForList("SELECT id FROM fin_request WHERE id=? FOR UPDATE", String.class, id).isEmpty())
            throw new ApiError(403, "FORBIDDEN");
        Request r = db.queryForObject(REVIEW_QUERY + " WHERE r.id=?", REQUEST, id);
        boolean withdraw = "WITHDRAW".equals(decision);
        boolean allowed = withdraw
            ? a.assignmentId().equals(r.seat()) && a.personId().equals(r.person()) && a.deptId().equals(r.dept())
            : a.assignmentId().equals(r.reviewer()) && !a.personId().equals(r.person())
                && stillAssigned(r, seats(), grants());
        if (!allowed) throw new ApiError(403, "FORBIDDEN");
        if (!"PENDING".equals(r.status())) throw new ApiError(409, "NOT_PENDING");
        boolean approve = "APPROVE".equals(decision);
        OffsetDateTime at = now();
        String status = approve ? "APPROVED" : withdraw ? "WITHDRAWN" : "REJECTED";
        int changed = db.update("""
            UPDATE fin_request SET status=?,closed_at=? WHERE id=? AND status='PENDING'
            """, status, at, id);
        if (changed != 1) throw new ApiError(409, "NOT_PENDING");
        boolean commitment = approve && "PURCHASE".equals(r.kind());
        if (!commitment) {
            int applied = db.update("""
                UPDATE fin_budget SET held_cents=held_cents-?,used_cents=used_cents+?
                 WHERE dept_id=? AND held_cents>=?
                """, r.cents(), approve ? r.cents() : 0L, r.dept(), r.cents());
            if (applied != 1) throw new IllegalStateException("Unbalanced finance hold");
        }
        if (!approve && "EXPENSE".equals(r.kind())) {
            if (db.update("DELETE FROM fin_invoice WHERE request_id=?", id) != 1) {
                throw new IllegalStateException("Missing invoice reservation");
            }
        }
        post(id, commitment ? "COMMITMENT" : approve ? "USE" : "RELEASE", r.cents(), at);
        return Map.of("id", id);
    }
}
