package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class SealRegistryTest {
    @Autowired SealRegistry registry;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private Actor seat(String id) { return directory.require(id); }
    private SealRegistry.RegistryView view(String actor) { return registry.view(seat(actor)); }
    private SealRegistry.Seal seal(String actor, String id) {
        return view(actor).seals().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }
    private SealRegistry.Change change(String actor, String id) {
        return view(actor).changes().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }
    private String propose(String actor, Map<String, String> fields) {
        return registry.command(seat(actor), "seal.change", json.valueToTree(fields));
    }
    private String propose(String kind, String id) {
        return propose("ma", Map.of("kind", kind, "sealId", id));
    }
    private String create(String manager, String keeper, String name, String type) {
        return propose(manager, Map.of("kind", "CREATE", "name", name, "type", type, "keeperId", keeper));
    }
    private void review(String reviewer, String id, String decision) {
        assertEquals(id, registry.command(seat(reviewer), "seal.review",
            json.valueToTree(Map.of("id", id, "decision", decision))));
    }
    private void approve(String id) { review("dir", id, "APPROVE"); }
    private static void expect(String code, Executable action) {
        assertEquals(code, assertThrows(ApiError.class, action).code());
    }

    @Test
    void exactSeedScopeAndPrivilegesFollowCurrentSeat() {
        assertEquals(List.of("A-DEPT", "A-OFFICIAL"), view("a1").seals().stream().map(SealRegistry.Seal::id).toList());
        assertTrue(view("a1").seals().stream().allMatch(s -> s.keeperId().equals("a2") && s.canApply()));
        assertEquals("b2", seal("b1", "B-DEPT").keeperId());
        assertTrue(seal("b1", "B-DEPT").canApply());
        assertEquals(3, view("dir").seals().size());
        assertTrue(view("ma").canCreate());
        assertFalse(view("dir").canCreate());
        assertFalse(view("a2").canCreate());
        assertTrue(view("a2").keepers().isEmpty());
        assertTrue(view("ma").changes().isEmpty());
        for (String actor : List.of("ma", "dir", "a2")) assertFalse(seal(actor, "A-DEPT").canApply());
        expect("FORBIDDEN", () -> registry.lock(seat("b1"), "A-DEPT"));
        expect("FORBIDDEN", () -> propose("mb", Map.of("kind", "SUSPEND", "sealId", "A-DEPT")));
        expect("FORBIDDEN", () -> create("a1", "a2", "未授权", "OFFICIAL"));
        expect("FORBIDDEN", () -> create("ma", "b2", "跨部", "DEPARTMENT"));
        expect("INVALID_INPUT", () -> create("ma", "a2", "非法类型", "NONE"));
        expect("INVALID_INPUT", () -> propose("ma", Map.of(
            "kind", "SUSPEND", "sealId", "A-DEPT", "status", "APPROVED")));
    }

    @Test
    void independentCreateActivationSuspensionReactivationAndFinalDestruction() {
        String proposal = create("ma", "a2", "测试部门章", "DEPARTMENT");
        var pending = change("dir", proposal);
        assertEquals("DEPARTMENT", pending.sealType());
        assertTrue(pending.canDecide());
        assertFalse(change("ma", proposal).canDecide());
        assertTrue(view("a1").changes().isEmpty());
        assertTrue(view("mb").changes().isEmpty());
        String id = pending.sealId();
        assertTrue(view("ma").seals().stream().noneMatch(s -> s.id().equals(id)));
        expect("FORBIDDEN", () -> review("ma", proposal, "APPROVE"));
        expect("CONFLICT", () -> create("ma", "a2", "测试部门章", "OFFICIAL"));
        approve(proposal);
        expect("CONFLICT", () -> approve(proposal));
        assertEquals("REGISTERED", seal("ma", id).state());
        assertEquals(1L, seal("ma", id).version());
        assertFalse(seal("a1", id).canApply());
        String activate = propose("ACTIVATE", id);
        expect("CONFLICT", () -> propose("DESTROY", id));
        assertFalse(seal("ma", id).canManage());
        approve(activate);
        assertTrue(seal("a1", id).canApply());
        expect("SEAL_POLICY", () -> propose("DESTROY", id));
        approve(propose("SUSPEND", id));
        assertEquals("SUSPENDED", registry.lock(seat("a1"), id).state());
        assertFalse(seal("a1", id).canApply());
        approve(propose("ACTIVATE", id));
        approve(propose("SUSPEND", id));
        approve(propose("DESTROY", id));
        assertEquals("DESTROYED", registry.lock(seat("dir"), id).state());
        assertEquals(6L, seal("ma", id).version());
        assertFalse(seal("ma", id).canManage());
        expect("SEAL_POLICY", () -> propose("ACTIVATE", id));
    }

    @Test
    void unsupportedTypesMayBeRegisteredButRemainIneligibleForUse() {
        for (String type : List.of("CONTRACT", "FINANCE", "PERSONAL", "OVERSEAS", "HR")) {
            String proposal = create("ma", "a2", "登记-" + type, type);
            approve(proposal);
            String id = change("dir", proposal).sealId();
            approve(propose("ACTIVATE", id));
            assertFalse(registry.lock(seat("a1"), id).canApply());
        }
    }

    @Test
    void handoverRequiresAnIndependentKeeperAndRevokesTheOldVersion() {
        var previous = registry.lock(seat("ma"), "A-DEPT");
        var handover = Map.of("kind", "HANDOVER", "sealId", previous.id(), "keeperId", "a1");
        expect("SEAL_POLICY", () -> propose("ma", Map.of(
            "kind", "HANDOVER", "sealId", previous.id(), "keeperId", "a2")));
        String first = propose("ma", handover);
        review("dir", first, "REJECT");
        assertEquals("REJECTED", change("ma", first).status());
        assertEquals(previous.version(), seal("ma", previous.id()).version());
        assertTrue(registry.keeperCurrent(previous));
        String second = propose("ma", handover);
        approve(second);
        var updated = seal("a1", previous.id());
        assertEquals(previous.version() + 1, updated.version());
        assertFalse(registry.keeperCurrent(previous));
        assertEquals("a1", updated.keeperId());
        assertFalse(updated.canApply());
        assertTrue(seal("a2", previous.id()).canApply());
        assertTrue(seal("b1", "B-DEPT").canApply());
    }

    @Test
    void seatSubstitutionCannotInheritPendingApprovalOrKeeperAuthority() {
        String id = create("ma", "a1", "交接核验", "DEPARTMENT");
        db.update("UPDATE oa_assignment SET person_id='p6' WHERE id='a1'");
        expect("SEAL_CHANGED", () -> approve(id));
        review("dir", id, "REJECT");
        String second = propose("SUSPEND", "A-DEPT");
        db.update("UPDATE oa_assignment SET person_id='p6' WHERE id='ma'");
        expect("SEAL_CHANGED", () -> approve(second));
        db.update("UPDATE oa_assignment SET person_id='p2' WHERE id='dir'");
        expect("FORBIDDEN", () -> approve(second));
        var before = seal("a2", "A-DEPT");
        db.update("UPDATE oa_assignment SET person_id='p1' WHERE id='a2'");
        assertFalse(registry.keeperCurrent(before));
        assertFalse(seal("a1", "A-DEPT").canApply());
    }

    @Test
    void roleConflictsUseNaturalPersonsAcrossAssignmentsAndMissingManagerBlocksApplication() {
        db.update("INSERT INTO oa_assignment VALUES('alt-keeper','p5','A','EMPLOYEE','ma',TRUE)");
        assertFalse(seal("alt-keeper", "A-DEPT").canApply());
        db.update("INSERT INTO oa_assignment VALUES('alt-manager','p2','A','EMPLOYEE','ma',TRUE)");
        expect("FORBIDDEN", () -> create("ma", "alt-manager", "自管章", "OFFICIAL"));
        db.update("INSERT INTO oa_assignment VALUES('alt-director','p4','A','EMPLOYEE','ma',TRUE)");
        expect("FORBIDDEN", () -> create("ma", "alt-director", "审批人兼保管人", "OFFICIAL"));
        db.update("INSERT INTO oa_assignment VALUES('alt-auditor','p7','A','EMPLOYEE','ma',TRUE)");
        assertFalse(seal("alt-auditor", "A-DEPT").canApply());
        expect("FORBIDDEN", () -> create("ma", "alt-auditor", "审计人兼保管人", "OFFICIAL"));
        db.update("UPDATE oa_assignment SET manager_id=NULL WHERE id='a1'");
        assertFalse(seal("a1", "A-DEPT").canApply());
        db.update("UPDATE oa_assignment SET manager_id='ma' WHERE id='a1'");
        db.update("INSERT INTO oa_assignment VALUES('second-management','p1','B','MANAGER','dir',TRUE)");
        assertFalse(seal("a1", "A-DEPT").canApply());
        assertFalse(registry.applicantCurrent(seat("b1"), seal("b1", "B-DEPT")));
    }

    @Test
    void activeLoanBlocksNewChangeAndAlreadyPendingReviewUntilExactReturn() {
        String id = "A-OFFICIAL";
        String pending = propose("SUSPEND", id);
        registry.lock(seat("a2"), id);
        registry.checkout(id, "loan-1");
        assertTrue(registry.onLoan(id));
        assertFalse(change("dir", pending).canDecide());
        assertFalse(seal("a1", id).canApply());
        expect("SEAL_BUSY", () -> registry.checkout(id, "loan-2"));
        expect("SEAL_BUSY", () -> registry.checkin(id, "loan-2"));
        expect("SEAL_BUSY", () -> propose("ma", Map.of("kind", "HANDOVER", "sealId", id, "keeperId", "a1")));
        expect("SEAL_BUSY", () -> approve(pending));
        assertTrue(registry.onLoan(id));
        registry.checkin(id, "loan-1");
        assertFalse(registry.onLoan(id));
        approve(pending);
        assertEquals("SUSPENDED", seal("ma", id).state());
    }

    private void addDepartment(String dept, String entity, String branch) {
        db.update("INSERT INTO oa_dept VALUES (?,?,?,?)", dept, dept, branch, entity);
        for (String role : List.of("DIRECTOR", "MANAGER", "EMPLOYEE")) {
            String id = dept + "-" + role;
            String manager = switch (role) {
                case "MANAGER" -> dept + "-DIRECTOR";
                case "EMPLOYEE" -> dept + "-MANAGER";
                default -> null;
            };
            db.update("INSERT INTO oa_person VALUES (?,?,?,TRUE)", id, id, id);
            db.update("INSERT INTO oa_assignment VALUES (?,?,?,?,?,TRUE)", id, id, dept, role, manager);
        }
    }

    @Test
    void differentEntitySameBranchAndSameEntityDifferentBranchAreBothIsolated() {
        addDepartment("X", "e2", "sh");
        addDepartment("Y", "e1", "nj");
        String local = propose("SUSPEND", "A-DEPT");
        for (String dept : List.of("X", "Y")) {
            String foreignManager = dept + "-MANAGER";
            String foreignDirector = dept + "-DIRECTOR";
            String pending = create(foreignManager, dept + "-EMPLOYEE", "异域部门章", "DEPARTMENT");
            assertTrue(view(foreignDirector).seals().isEmpty());
            assertTrue(view("dir").changes().stream().noneMatch(p -> p.id().equals(pending)));
            expect("FORBIDDEN", () -> approve(pending));
            expect("FORBIDDEN", () -> review(foreignDirector, local, "APPROVE"));
            expect("FORBIDDEN", () -> registry.lock(seat(foreignDirector), "A-DEPT"));
            review(foreignDirector, pending, "APPROVE");
            String id = change(foreignDirector, pending).sealId();
            assertEquals(1, view(foreignDirector).seals().size());
            assertTrue(view("dir").seals().stream().noneMatch(s -> s.id().equals(id)));
            expect("FORBIDDEN", () -> registry.lock(seat("dir"), id));
            expect("FORBIDDEN", () -> propose("ACTIVATE", id));
        }
    }
}
