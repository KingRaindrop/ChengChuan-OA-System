package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class SealRegistry {
    public record Seal(String id, String name, String type, String state, String keeperId, String keeperName,
                       String deptId, String entityId, String branchId, long version,
                       boolean canManage, boolean canApply) {}
    public record Change(String id, String sealId, String sealName, String kind, String status, String applicant,
                         String targetName, boolean canDecide, String createdAt, String sealType) {}
    public record Keeper(String id, String name) {}
    public record RegistryView(List<Seal> seals, List<Change> changes, boolean canCreate, List<Keeper> keepers) {}

    private record Scope(String dept, String entity, String branch) {}
    private record Binding(String id, String person, String name) {
        Binding(Actor actor) { this(actor.assignmentId(), actor.personId(), actor.name()); }
        boolean matches(Actor actor) {
            return actor != null && id.equals(actor.assignmentId()) && person.equals(actor.personId());
        }
    }
    private record Ledger(String id, String name, String type, String state, Scope scope, Binding keeper,
                          long version, String loan) {}
    private record Proposal(String id, String seal, String name, String type, String kind, String state, Scope scope,
                            long base, Binding applicant, String reviewerSeat, String reviewerPerson,
                            Binding target, String createdAt) {}

    private static final Set<String> TYPES = Set.of("DEPARTMENT", "CONTRACT", "FINANCE", "OFFICIAL",
        "PERSONAL", "HR", "OVERSEAS");
    private static final Set<String> ENABLED = Set.of("DEPARTMENT", "OFFICIAL");
    private final JdbcTemplate db;
    private final Directory directory;
    private final SealJournal journal;
    private final Clock clock;

    public SealRegistry(JdbcTemplate db, Directory directory, SealJournal journal, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.journal = journal;
        this.clock = clock;
    }

    private static ApiError forbidden() { return new ApiError(403, "FORBIDDEN"); }
    private static ApiError invalid() { return new ApiError(400, "INVALID_INPUT"); }
    private static ApiError conflict() { return new ApiError(409, "CONFLICT"); }
    private static ApiError changed() { return new ApiError(409, "SEAL_CHANGED"); }
    private static ApiError busy() { return new ApiError(409, "SEAL_BUSY"); }
    private static ApiError policy() { return new ApiError(409, "SEAL_POLICY"); }

    private static Scope scope(ResultSet rs) throws SQLException {
        return new Scope(rs.getString("dept_id"), rs.getString("entity_id"), rs.getString("branch_id"));
    }

    private static final RowMapper<Ledger> LEDGER = (rs, n) -> new Ledger(
        rs.getString("id"), rs.getString("seal_name"), rs.getString("seal_type"), rs.getString("state"),
        scope(rs), new Binding(rs.getString("keeper_id"), rs.getString("keeper_person"), rs.getString("keeper_name")),
        rs.getLong("version"), rs.getString("loan_request"));

    private static final RowMapper<Proposal> PROPOSAL = (rs, n) -> new Proposal(
        rs.getString("id"), rs.getString("seal_id"), rs.getString("seal_name"), rs.getString("seal_type"),
        rs.getString("kind"), rs.getString("status"), scope(rs), rs.getLong("base_version"),
        new Binding(rs.getString("applicant_id"), rs.getString("applicant_person"), rs.getString("applicant_name")),
        rs.getString("reviewer_id"), rs.getString("reviewer_person"),
        rs.getString("target_id") == null ? null :
            new Binding(rs.getString("target_id"), rs.getString("target_person"), rs.getString("target_name")),
        rs.getObject("created_at", OffsetDateTime.class).toInstant().toString());

    // Only seats in this entity and branch can participate. Conflicting roles follow the person across seats.
    private record Staff(Map<String, Actor> seats, Set<String> management) {
        boolean employee(Actor actor, Scope scope) {
            return actor != null && actor.role().equals("EMPLOYEE") && actor.deptId().equals(scope.dept())
                && !management.contains(actor.personId());
        }
        Actor director(Actor manager) {
            if (manager == null || !manager.role().equals("MANAGER")
                || !manager.equals(seats.get(manager.assignmentId()))) return null;
            Actor director = seats.get(manager.managerId());
            return director != null && director.role().equals("DIRECTOR")
                && !director.personId().equals(manager.personId()) ? director : null;
        }
        boolean keeper(Ledger row) {
            Actor actor = seats.get(row.keeper().id());
            return row.keeper().matches(actor) && employee(actor, row.scope());
        }
        boolean applicant(Actor actor, Ledger row) {
            Actor live = seats.get(actor.assignmentId());
            if (!employee(live, row.scope()) || !live.personId().equals(actor.personId())
                || !live.empNo().equals(actor.empNo()) || !live.deptId().equals(actor.deptId())
                || live.personId().equals(row.keeper().person())) return false;
            Actor manager = seats.get(live.managerId());
            if (manager == null || !manager.role().equals("MANAGER")
                || !manager.deptId().equals(live.deptId()) || manager.personId().equals(live.personId())
                || manager.personId().equals(row.keeper().person())) return false;
            if (!row.type().equals("OFFICIAL")) return true;
            Actor director = director(manager);
            return director != null && !director.personId().equals(row.keeper().person())
                && !director.personId().equals(live.personId());
        }
    }

    private Staff staff(Scope scope) {
        Set<String> departments = new HashSet<>(db.queryForList(
            "SELECT id FROM oa_dept WHERE entity_id=? AND branch_id=?", String.class, scope.entity(), scope.branch()));
        // Directory.active deliberately omits audit seats. Exclude their holders' alternate seats too.
        Set<String> auditors = new HashSet<>(db.queryForList(
            "SELECT person_id FROM oa_assignment WHERE role_code='AUDITOR' AND active", String.class));
        Map<String, Actor> seats = new LinkedHashMap<>();
        Set<String> management = new HashSet<>();
        for (Actor seat : directory.active()) {
            if (auditors.contains(seat.personId())) continue;
            if (departments.contains(seat.deptId())) seats.put(seat.assignmentId(), seat);
            if (!seat.role().equals("EMPLOYEE")) management.add(seat.personId());
        }
        return new Staff(seats, management);
    }

    private Actor current(Actor actor) {
        Actor live = directory.require(actor.assignmentId());
        if (!live.equals(actor) || live.role().equals("AUDITOR")) throw forbidden();
        return live;
    }

    private Scope scope(Actor actor) {
        return db.queryForObject("SELECT id AS dept_id,entity_id,branch_id FROM oa_dept WHERE id=?",
            (rs, n) -> scope(rs), actor.deptId());
    }

    public void seed() {
        seedSeal("A-DEPT", "产品设计部部门章", "DEPARTMENT", "ma", "a2");
        seedSeal("A-OFFICIAL", "产品设计部公章", "OFFICIAL", "ma", "a2");
        seedSeal("B-DEPT", "数字技术部部门章", "DEPARTMENT", "mb", "b2");
    }

    private void seedSeal(String id, String name, String type, String managerId, String keeperId) {
        Actor manager = directory.require(managerId);
        Scope scope = scope(manager);
        Actor keeper = directory.require(keeperId);
        if (!staff(scope).employee(keeper, scope)) throw forbidden();
        register(id, name, type, scope, new Binding(keeper), "ACTIVE");
        journal.append(manager, id, id, "SEAL_SEEDED", "ACTIVE v1");
    }

    private void register(String id, String name, String type, Scope scope, Binding keeper, String state) {
        db.update("""
            INSERT INTO seal_registry(id,seal_name,seal_type,entity_id,branch_id,dept_id,
                                      keeper_id,keeper_person,keeper_name,state,version)
            VALUES (?,?,?,?,?,?,?,?,?,?,1)
            """, id, name, type, scope.entity(), scope.branch(), scope.dept(),
            keeper.id(), keeper.person(), keeper.name(), state);
    }

    private static boolean independent(Actor manager, Actor director, Ledger row) {
        return director != null && !manager.personId().equals(row.keeper().person())
            && !director.personId().equals(row.keeper().person());
    }

    private Seal project(Ledger row, Actor viewer, Staff staff, boolean hasPending) {
        boolean manage = !row.state().equals("DESTROYED") && row.loan() == null && !hasPending
            && viewer.deptId().equals(row.scope().dept()) && independent(viewer, staff.director(viewer), row);
        boolean apply = row.state().equals("ACTIVE") && row.loan() == null && ENABLED.contains(row.type())
            && staff.keeper(row) && staff.applicant(viewer, row);
        return new Seal(row.id(), row.name(), row.type(), row.state(), row.keeper().id(), row.keeper().name(),
            row.scope().dept(), row.scope().entity(), row.scope().branch(), row.version(), manage, apply);
    }

    private static boolean reviewer(Actor actor, Proposal p) {
        return actor.role().equals("DIRECTOR") && actor.assignmentId().equals(p.reviewerSeat())
            && actor.personId().equals(p.reviewerPerson()) && !actor.personId().equals(p.applicant().person())
            && (p.target() == null || !actor.personId().equals(p.target().person()));
    }

    public RegistryView view(Actor actor) {
        Actor viewer = current(actor);
        Scope scope = scope(viewer);
        Staff staff = staff(scope);
        boolean director = viewer.role().equals("DIRECTOR");
        boolean canCreate = staff.director(viewer) != null;
        List<Keeper> keepers = canCreate ? staff.seats().values().stream()
            .filter(a -> staff.employee(a, scope)).map(a -> new Keeper(a.assignmentId(), a.name())).toList() : List.of();
        List<Ledger> rows = db.query("""
            SELECT * FROM seal_registry WHERE entity_id=? AND branch_id=? AND (dept_id=? OR ?)
            ORDER BY id
            """, LEDGER, scope.entity(), scope.branch(), scope.dept(), director);
        List<Change> changes = new ArrayList<>();
        Set<String> pending = new HashSet<>();
        Set<String> loans = new HashSet<>();
        for (Ledger row : rows) if (row.loan() != null) loans.add(row.id());
        if (director || viewer.role().equals("MANAGER")) {
            List<Proposal> proposals = db.query("""
                SELECT * FROM seal_change WHERE entity_id=? AND branch_id=? AND (dept_id=? OR ?)
                ORDER BY created_at DESC,id
                """, PROPOSAL, scope.entity(), scope.branch(), scope.dept(), director);
            for (Proposal p : proposals) {
                boolean open = p.state().equals("PENDING");
                if (open) pending.add(p.seal());
                boolean mine = reviewer(viewer, p);
                if (!mine && !p.applicant().matches(viewer)) continue;
                changes.add(new Change(p.id(), p.seal(), p.name(), p.kind(), p.state(), p.applicant().name(),
                    p.target() == null ? null : p.target().name(), open && mine && !loans.contains(p.seal()),
                    p.createdAt(), p.type()));
            }
        }
        List<Seal> seals = rows.stream().map(row -> project(row, viewer, staff, pending.contains(row.id()))).toList();
        return new RegistryView(seals, changes, canCreate, keepers);
    }

    private Ledger lockRow(Actor actor, Scope scope, String id) {
        return db.query("""
            SELECT * FROM seal_registry WHERE id=? AND entity_id=? AND branch_id=?
              AND (dept_id=? OR ?) FOR UPDATE
            """, LEDGER, id, scope.entity(), scope.branch(), scope.dept(), actor.role().equals("DIRECTOR"))
            .stream().findFirst().orElseThrow(SealRegistry::forbidden);
    }

    private boolean pending(String id) {
        return !db.queryForList("SELECT id FROM seal_change WHERE pending_seal=?", String.class, id).isEmpty();
    }

    public Seal lock(Actor actor, String sealId) {
        Actor live = current(actor);
        Scope scope = scope(live);
        Ledger row = lockRow(live, scope, sealId);
        return project(row, live, staff(scope), pending(sealId));
    }

    private Optional<Ledger> matching(Seal seal) {
        return db.query("""
            SELECT * FROM seal_registry WHERE id=? AND entity_id=? AND branch_id=? AND dept_id=?
              AND keeper_id=? AND version=?
            """, LEDGER, seal.id(), seal.entityId(), seal.branchId(), seal.deptId(), seal.keeperId(), seal.version())
            .stream().findFirst();
    }

    public boolean keeperCurrent(Seal seal) {
        return matching(seal).map(r -> staff(r.scope()).keeper(r)).orElse(false);
    }

    public boolean applicantCurrent(Actor actor, Seal seal) {
        return matching(seal).map(r -> staff(r.scope()).applicant(actor, r)).orElse(false);
    }

    public boolean onLoan(String sealId) {
        return db.query("SELECT loan_request FROM seal_registry WHERE id=?",
            (rs, n) -> rs.getString(1) != null, sealId).stream().findFirst().orElseThrow(SealRegistry::forbidden);
    }

    // SealService already holds the registry lock and journals the corresponding request transition.
    public void checkout(String sealId, String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) throw invalid();
        if (db.update("""
            UPDATE seal_registry SET loan_request=? WHERE id=? AND state='ACTIVE' AND loan_request IS NULL
            """, requestId, sealId) != 1) throw busy();
    }

    // Fail closed on a post-use discrepancy. Re-enabling still requires a normal approved change.
    void suspendOnDiscrepancy(Seal seal) {
        if (db.update("""
            UPDATE seal_registry SET state='SUSPENDED', version=version+1
            WHERE id=? AND state='ACTIVE' AND version=? AND loan_request IS NULL
            """,seal.id(),seal.version()) != 1) throw changed();
    }

    public void checkin(String sealId, String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) throw invalid();
        if (db.update("UPDATE seal_registry SET loan_request=NULL WHERE id=? AND loan_request=?",
                sealId, requestId) != 1) throw busy();
    }

    public String command(Actor actor, String action, JsonNode body) {
        Actor live = current(actor);
        if (!body.isObject()) throw invalid();
        return switch (action) {
            case "seal.change" -> propose(live, body);
            case "seal.review" -> review(live, body);
            default -> throw invalid();
        };
    }

    private static void fields(JsonNode body, String... names) {
        if (body.size() != names.length) throw invalid();
        for (String name : names) if (!body.has(name)) throw invalid();
    }

    private static String nextState(String kind, String state) {
        return switch (kind) {
            case "ACTIVATE" -> {
                if (!Set.of("REGISTERED", "SUSPENDED").contains(state)) throw policy();
                yield "ACTIVE";
            }
            case "SUSPEND" -> {
                if (!state.equals("ACTIVE")) throw policy();
                yield "SUSPENDED";
            }
            case "HANDOVER" -> {
                if (state.equals("DESTROYED")) throw policy();
                yield state;
            }
            case "DESTROY" -> {
                if (!Set.of("REGISTERED", "SUSPENDED").contains(state)) throw policy();
                yield "DESTROYED";
            }
            default -> throw invalid();
        };
    }

    // CREATE has no seal row yet. Serialize reservations for a department on its existing directory row.
    private void lockDepartment(Scope scope) {
        if (db.queryForList("""
            SELECT id FROM oa_dept WHERE id=? AND entity_id=? AND branch_id=? FOR UPDATE
            """, String.class, scope.dept(), scope.entity(), scope.branch()).isEmpty()) throw forbidden();
    }

    private String propose(Actor manager, JsonNode body) {
        if (!manager.role().equals("MANAGER")) throw forbidden();
        Scope scope = scope(manager);
        String kind = Inputs.text(body, "kind", 16);
        String sealId, name, type;
        long base;
        Ledger row = null;
        if (kind.equals("CREATE")) {
            fields(body, "kind", "name", "type", "keeperId");
            name = Inputs.text(body, "name", 80);
            type = Inputs.text(body, "type", 16);
            if (!TYPES.contains(type) || name.chars().anyMatch(Character::isISOControl)) throw invalid();
            lockDepartment(scope);
            if (!db.queryForList("""
                SELECT id FROM seal_registry WHERE entity_id=? AND branch_id=? AND dept_id=? AND seal_name=?
                UNION ALL
                SELECT id FROM seal_change WHERE entity_id=? AND branch_id=? AND dept_id=? AND seal_name=?
                    AND kind='CREATE' AND status='PENDING'
                """, String.class, scope.entity(), scope.branch(), scope.dept(), name,
                scope.entity(), scope.branch(), scope.dept(), name).isEmpty()) throw conflict();
            base = 0;
            sealId = "S-" + UUID.randomUUID();
        } else {
            if (kind.equals("HANDOVER")) fields(body, "kind", "sealId", "keeperId");
            else fields(body, "kind", "sealId");
            sealId = Inputs.text(body, "sealId", 64);
            row = lockRow(manager, scope, sealId);
            if (row.loan() != null) throw busy();
            if (pending(sealId)) throw conflict();
            nextState(kind, row.state());
            name = row.name();
            type = row.type();
            base = row.version();
        }
        Staff staff = staff(scope);
        Actor director = staff.director(manager);
        if (director == null || (row != null && !independent(manager, director, row))) throw forbidden();
        if (kind.equals("ACTIVATE") && !staff.keeper(row)) throw changed();
        Actor target = null;
        if (kind.equals("CREATE") || kind.equals("HANDOVER")) {
            target = staff.seats().get(Inputs.text(body, "keeperId", 96));
            if (!staff.employee(target, scope)) throw forbidden();
            if (row != null && target.personId().equals(row.keeper().person())) throw policy();
        }
        String id = "SC-" + UUID.randomUUID();
        db.update("""
            INSERT INTO seal_change(id,seal_id,pending_seal,entity_id,branch_id,dept_id,
                seal_name,seal_type,kind,status,base_version,applicant_id,applicant_person,applicant_name,
                reviewer_id,reviewer_person,target_id,target_person,target_name,created_at)
            VALUES (?,?,?,?,?,?,?,?,?,'PENDING',?,?,?,?,?,?,?,?,?,?)
            """, id, sealId, sealId, scope.entity(), scope.branch(), scope.dept(), name, type, kind, base,
            manager.assignmentId(), manager.personId(), manager.name(), director.assignmentId(), director.personId(),
            target == null ? null : target.assignmentId(), target == null ? null : target.personId(),
            target == null ? null : target.name(), clock.instant().atOffset(ZoneOffset.UTC));
        journal.append(manager, sealId, id, "SEAL_CHANGE_PROPOSED", kind + " v" + base);
        return id;
    }

    private Proposal proposal(String id, Scope scope, boolean lock) {
        return db.query("""
            SELECT * FROM seal_change WHERE id=? AND entity_id=? AND branch_id=?
            """ + (lock ? " FOR UPDATE" : ""), PROPOSAL, id, scope.entity(), scope.branch())
            .stream().findFirst().orElseThrow(SealRegistry::forbidden);
    }

    private String review(Actor director, JsonNode body) {
        if (!director.role().equals("DIRECTOR")) throw forbidden();
        fields(body, "id", "decision");
        String id = Inputs.text(body, "id", 64);
        String decision = Inputs.text(body, "decision", 12);
        if (!Set.of("APPROVE", "REJECT").contains(decision)) throw invalid();
        Scope scope = scope(director);
        Proposal before = proposal(id, scope, false);
        if (!reviewer(director, before)) throw forbidden();
        Ledger row = null;
        if (before.kind().equals("CREATE")) lockDepartment(before.scope());
        else row = lockRow(director, scope, before.seal());
        Proposal p = proposal(id, scope, true);
        if (!reviewer(current(director), p)) throw forbidden();
        if (!p.state().equals("PENDING")) throw conflict();
        if (row != null && row.loan() != null) throw busy();
        boolean approve = decision.equals("APPROVE");
        if (approve) approve(p, row, director);
        String status = approve ? "APPROVED" : "REJECTED";
        if (db.update("""
            UPDATE seal_change SET status=?,pending_seal=NULL,decided_at=? WHERE id=? AND status='PENDING'
            """, status, clock.instant().atOffset(ZoneOffset.UTC), id) != 1) throw conflict();
        journal.append(director, p.seal(), id, "SEAL_CHANGE_" + status, p.kind() + " v" + (p.base() + (approve ? 1 : 0)));
        return id;
    }

    private void approve(Proposal p, Ledger row, Actor director) {
        Staff staff = staff(p.scope());
        Actor manager = staff.seats().get(p.applicant().id());
        if (!p.applicant().matches(manager) || !p.scope().dept().equals(manager.deptId())
            || !director.equals(staff.director(manager))) throw changed();
        if (p.target() != null) {
            Actor target = staff.seats().get(p.target().id());
            if (!p.target().matches(target) || !staff.employee(target, p.scope())) throw changed();
        }
        if (p.kind().equals("CREATE")) {
            register(p.seal(), p.name(), p.type(), p.scope(), p.target(), "REGISTERED");
            return;
        }
        if (row == null || row.version() != p.base() || !row.scope().equals(p.scope())) throw changed();
        if (!independent(manager, director, row)) throw forbidden();
        if (p.kind().equals("ACTIVATE") && !staff.keeper(row)) throw changed();
        String state = nextState(p.kind(), row.state());
        Binding keeper = p.target() == null ? row.keeper() : p.target();
        if (db.update("""
            UPDATE seal_registry SET state=?,keeper_id=?,keeper_person=?,keeper_name=?,version=version+1
            WHERE id=? AND version=? AND loan_request IS NULL
            """, state, keeper.id(), keeper.person(), keeper.name(), row.id(), p.base()) != 1) throw changed();
    }
}
