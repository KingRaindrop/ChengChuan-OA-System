package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:people_governance;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class PeopleGovernanceTest {
    @Autowired PeopleGovernance people;
    @Autowired Directory directory;
    @Autowired CollabService collab;
    @Autowired WorkspaceService workspace;
    @Autowired PilotData pilotData;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    private Actor actor(String id) { return directory.require(id); }
    private Object act(String seat, String code, String id) { return act(seat,code,Map.of("id",id)); }
    private Object act(String seat, String code, Map<String,?> body) {
        return people.command(actor(seat),"people."+code,json.valueToTree(body));
    }
    private void score(String seat,String id,int value) {
        act(seat,"score",Map.of("id",id,"score",value));
    }
    private List<GovEntry> view(String seat) { return people.view(actor(seat)); }
    private Optional<GovEntry> entry(String seat,String id) {
        return view(seat).stream().filter(e -> id.equals(e.id())).findFirst();
    }
    private static void expect(String expected, Executable action) {
        assertEquals(expected,assertThrows(ApiError.class,action).code());
    }
    private String state(String id) {
        return db.queryForObject("SELECT state FROM people_asset WHERE id=?",String.class,id);
    }
    private String session(String seat) {
        return (String)workspace.session("",seat,true,UUID.randomUUID().toString()).get("token");
    }
    private void freeze() {
        act("hr","freeze",Map.of("id","EXIT-P1","empNo","SH01351"));
    }

    @Test
    void departmentWithoutAssetSiteCanOpenWorkspaceButCannotClaimStock() {
        db.update("INSERT INTO oa_dept VALUES ('C','新增部门','sh','e1')");
        db.update("INSERT INTO fin_budget(dept_id,limit_cents) VALUES ('C',100000)");
        db.update("UPDATE oa_assignment SET dept_id='C' WHERE id='a2'");
        var home = workspace.view(session("a2"));
        assertEquals("C", ((Actor)home.get("actor")).deptId());
        assertNotNull(home.get("time"));
        assertNotNull(home.get("finance"));
        assertTrue(view("a2").isEmpty());
        assertEquals("BLOCKED",entry("dir","SITE-MISSING-C").orElseThrow().state());
        expect("FORBIDDEN", () -> act("a2","claim","FA-002"));
        expect("FORBIDDEN", () -> act("a2","claim","FA-004"));
        assertEquals("STOCK",state("FA-002"));
    }

    @Test
    void inventoryRequiresAnExplicitGrantForThisEntityBranchAndDepartment() {
        db.update("INSERT INTO oa_dept VALUES ('C','新增部门','sh','e1')");
        db.update("UPDATE oa_assignment SET dept_id='C' WHERE id='a2'");
        db.update("""
            INSERT INTO people_asset_site(entity_id,branch_id,dept_id,site)
            VALUES ('e2','sh','C','SH-A03'), ('e1','other','C','SH-B08')
            """);
        assertTrue(view("a2").isEmpty());
        expect("FORBIDDEN", () -> act("a2","claim","FA-002"));
        db.update("INSERT INTO people_asset_site VALUES ('e1','sh','C','SH-A03')");
        assertTrue(entry("dir","SITE-MISSING-C").isEmpty());
        assertTrue(entry("a2","FA-002").isPresent());
        assertTrue(entry("a2","FA-004").isEmpty());
        db.update("INSERT INTO people_asset_site VALUES ('e1','sh','C','SH-B08')");
        assertTrue(entry("a2","FA-004").isPresent());
        assertTrue(entry("a2","FA-001").isEmpty());
        act("a2","claim","FA-004");
        db.update("DELETE FROM people_asset_site WHERE dept_id='C' AND branch_id='sh' AND site='SH-B08'");
        expect("FORBIDDEN", () -> act("dir","issue","FA-004"));
        assertEquals("REQUESTED",state("FA-004"));
        act("dir","decline","FA-004");
        assertTrue(entry("a2","FA-004").isEmpty());
    }

    @Test
    void removingTheSiteHidesStockButKeepsOnlyTheCorrectSeatsCustodyAndReturn() {
        db.update("DELETE FROM people_asset_site WHERE dept_id='A'");
        var held = entry("a1","FA-001").orElseThrow();
        assertEquals(List.of("people.returnAsset"),held.actions().stream().map(GovEntry.Action::code).toList());
        assertTrue(entry("a1","FA-002").isEmpty());
        assertTrue(entry("b1","FA-001").isEmpty());
        expect("FORBIDDEN", () -> act("a1","claim","FA-002"));
        expect("FORBIDDEN", () -> act("a1","transfer","FA-001"));
        expect("FORBIDDEN", () -> act("a1","repair","FA-001"));
        act("a1","returnAsset","FA-001");
        act("dir","accept","FA-001");
        assertEquals("STOCK",state("FA-001"));
        assertTrue(view("a1").isEmpty());
    }

    @Test
    void transferNeedsOneEligibleDestinationAndRechecksItAtHandover() {
        db.update("INSERT INTO oa_dept VALUES ('C','新增部门','sh','e1')");
        db.update("UPDATE oa_assignment SET dept_id='C' WHERE id='b1'");
        expect("FORBIDDEN", () -> act("a1","transfer","FA-001"));
        db.update("INSERT INTO people_asset_site VALUES ('e1','sh','C','SH-B08')");
        act("a1","transfer","FA-001");
        db.update("INSERT INTO people_asset_site VALUES ('e1','sh','C','SH-A03')");
        expect("FORBIDDEN", () -> act("dir","move","FA-001"));
        assertEquals("MOVING",state("FA-001"));
        db.update("DELETE FROM people_asset_site WHERE dept_id='C' AND site='SH-A03'");
        act("dir","move","FA-001");
        assertTrue(entry("a1","FA-001").isEmpty());
        assertTrue(entry("b1","FA-001").orElseThrow().detail().contains("SH-B08"));
    }

    @Test
    void existingPilotGetsLegacyAssetSitesOnlyOnFirstUpgrade() {
        db.update("DELETE FROM people_asset_site");
        db.update("DELETE FROM oa_seed WHERE revision='asset-sites-01'");
        pilotData.run(null);
        assertTrue(entry("a2","FA-002").isPresent());
        assertTrue(entry("b2","FA-004").isPresent());
        db.update("DELETE FROM people_asset_site WHERE dept_id='B'");
        pilotData.run(null);
        assertTrue(view("b2").isEmpty());
        assertEquals("HELD",state("FA-001"));
    }

    @Test
    void oneCardPerAcceptedReceiptAndOnlyTheCurrentCustodianCanIssue() {
        expect("FORBIDDEN", () -> act("ma","card","WMS-003"));
        expect("FORBIDDEN", () -> act("dir","card","PURCHASE-APPROVED"));
        assertEquals(Map.of("id","FA-003"),act("dir","card","WMS-003"));
        expect("CONFLICT", () -> act("dir","card","WMS-003"));
        assertTrue(entry("a1","FA-003").isEmpty());
        assertTrue(entry("b1","FA-003").isPresent());
        expect("FORBIDDEN", () -> act("a1","claim","FA-003"));
        act("b1","claim","FA-003");
        assertEquals("REQUESTED",state("FA-003"));
        expect("FORBIDDEN", () -> act("b1","issue","FA-003"));
        expect("FORBIDDEN", () -> act("b2","claim","FA-003"));
        act("dir","issue","FA-003");
        assertEquals("HELD",state("FA-003"));
        assertEquals("SH01351",db.queryForObject("SELECT emp_no FROM people_asset WHERE id='FA-003'",String.class));
        assertTrue(entry("a1","FA-003").isEmpty());
        db.update("UPDATE oa_person SET emp_no='NEW-NUMBER' WHERE id='p4'");
        assertTrue(view("dir").isEmpty());
        expect("FORBIDDEN", () -> act("dir","accept","FA-003"));
    }

    @Test
    void movingEquipmentRechecksBothSeatsAndNeverMovesPermissions() {
        assertTrue(entry("b1","FA-001").isEmpty());
        expect("FORBIDDEN", () -> act("b1","returnAsset","FA-001"));
        expect("INVALID_INPUT", () -> act("a1","transfer",Map.of("id","FA-001","target","b2")));
        act("a1","transfer","FA-001");
        assertEquals("MOVING",state("FA-001"));
        assertTrue(entry("b1","FA-001").isEmpty());
        db.update("UPDATE oa_assignment SET active=FALSE WHERE id='b1'");
        expect("FORBIDDEN", () -> act("dir","move","FA-001"));
        db.update("UPDATE oa_assignment SET active=TRUE WHERE id='b1'");
        act("dir","move","FA-001");
        assertTrue(entry("a1","FA-001").isEmpty());
        assertTrue(entry("b1","FA-001").orElseThrow().detail().contains("SH-B08"));
        assertTrue(entry("b2","FA-001").isEmpty());
        expect("FORBIDDEN", () -> act("a1","repair","FA-001"));
        act("b1","returnAsset","FA-001");
        act("dir","accept","FA-001");
        assertEquals("STOCK",state("FA-001"));
        assertNull(db.queryForObject("SELECT emp_no FROM people_asset WHERE id='FA-001'",String.class));
        assertEquals("b1",db.queryForObject("""
            SELECT assignment_id FROM people_asset_event WHERE asset_id='FA-001' AND action_code='ACCEPT'
            """,String.class));
    }

    @Test
    void serviceDeskRepairQuarantinesReturnedEquipmentUntilAuthorizedRestocking() {
        act("a1","repair","FA-001");
        expect("FORBIDDEN", () -> act("a1","repair","FA-001"));
        String incident = db.queryForObject("""
            SELECT i.id FROM people_asset a JOIN collab_ticket t ON t.id=a.repair_id AND t.reporter='a1'
              JOIN collab_incident i ON t.incident_id=i.id AND i.site='SH-A03' AND i.category='EQUIPMENT'
            WHERE a.id='FA-001'
            """,String.class);
        act("a1","returnAsset","FA-001");
        act("dir","accept","FA-001");
        assertEquals("REPAIR",state("FA-001"));
        assertTrue(entry("a2","FA-001").isEmpty());
        expect("FORBIDDEN", () -> act("dir","restock","FA-001"));
        for (String progress : List.of("PROCESSING","RESOLVED"))
            collab.command(actor("mb"),"collab.progress",json.valueToTree(Map.of("id",incident,"state",progress)));
        act("dir","restock","FA-001");
        assertEquals("STOCK",state("FA-001"));
    }

    @Test
    void eachManagerSeesOnlyTheirSliceAndOnlyHrArchivesTheWeightedResult() {
        expect("FORBIDDEN", () -> score("ma","PERF-B",80));
        expect("FORBIDDEN", () -> score("a1","PERF-A",80));
        expect("INVALID_INPUT", () -> score("ma","PERF-A",101));
        expect("INVALID_INPUT", () -> act("ma","score",Map.of("id","PERF-A","weight",99,"score",90)));
        score("ma","PERF-A",83);
        expect("CONFLICT", () -> score("ma","PERF-A",90));
        expect("CONFLICT", () -> act("hr","archive","PERF-P1"));
        assertTrue(entry("mb","PERF-A").isEmpty());
        score("mb","PERF-B",62);
        expect("FORBIDDEN", () -> act("dir","archive","PERF-P1"));
        act("hr","archive","PERF-P1");
        expect("CONFLICT", () -> act("hr","archive","PERF-P1"));
        assertEquals(7460,db.queryForObject("SELECT score_hundredths FROM people_cycle WHERE id='PERF-P1'",Integer.class));
        assertTrue(entry("hr","PERF-P1").orElseThrow().detail().contains("74.60"));
        assertTrue(view("ma").stream().noneMatch(e -> e.detail().contains("74.60") || e.detail().contains("62 分")));
        assertTrue(view("a1").stream().noneMatch(e -> e.module().equals("PERFORMANCE")));
    }

    @Test
    void substitutedManagerAndReusedHrSeatLoseAllOriginalAuthority() {
        db.update("UPDATE oa_assignment SET person_id='p5' WHERE id='ma'");
        assertTrue(view("ma").isEmpty());
        expect("FORBIDDEN", () -> score("ma","PERF-A",92));
        db.update("UPDATE oa_assignment SET person_id='p6' WHERE id='hr'");
        assertTrue(view("hr").isEmpty());
        expect("FORBIDDEN",this::freeze);
        assertEquals("p1",actor("a1").personId());
    }

    @Test
    void immediateFreezeRevokesAllSeatsButManagersAndCustodianCanStillCloseTheirTasks() {
        Actor former = actor("a1");
        String tokenA = session("a1"), tokenB = session("b1"), unrelated = session("a2");
        act("a1","transfer","FA-001");
        act("b1","claim","FA-004");
        expect("INVALID_INPUT", () -> act("hr","freeze",Map.of("id","EXIT-P1","empNo","SH01352")));
        expect("FORBIDDEN", () -> act("dir","freeze",Map.of("id","EXIT-P1","empNo","SH01351")));
        expect("CONFLICT", () -> act("hr","clear","EXIT-P1"));
        freeze();
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM oa_session WHERE person_id='p1'",Integer.class));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM oa_assignment WHERE person_id='p1' AND active",Integer.class));
        assertNotNull(workspace.view(unrelated));
        expect("SESSION_EXPIRED", () -> workspace.view(tokenA));
        expect("SESSION_EXPIRED", () -> workspace.view(tokenB));
        expect("FORBIDDEN", () -> session("b1"));
        expect("FORBIDDEN", () -> people.command(former,"people.claim",json.valueToTree(Map.of("id","FA-002"))));
        assertEquals("STOCK",state("FA-004"));
        assertEquals("RETURNING",state("FA-001"));
        assertEquals("BLOCKED",entry("hr","EXIT-P1").orElseThrow().state());
        score("ma","PERF-A",90);
        score("mb","PERF-B",80);
        act("hr","archive","PERF-P1");
        expect("CONFLICT", () -> act("hr","clear","EXIT-P1"));
        expect("FORBIDDEN", () -> act("hr","accept","FA-001"));
        act("dir","accept","FA-001");
        act("hr","clear","EXIT-P1");
        assertEquals("DONE",entry("hr","EXIT-P1").orElseThrow().state());
        expect("CONFLICT", () -> act("hr","clear","EXIT-P1"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM ot_post",Integer.class));
    }

    @Test
    void acceptingEveryPhysicalItemDoesNotBypassAnUnsealedReview() {
        freeze();
        act("dir","accept","FA-001");
        score("ma","PERF-A",100);
        score("mb","PERF-B",90);
        expect("CONFLICT", () -> act("hr","clear","EXIT-P1"));
        assertNull(db.queryForObject("SELECT ready_by FROM people_exit WHERE id='EXIT-P1'",String.class));
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode=DirtiesContext.MethodMode.AFTER_METHOD)
    void freezeRacingAnOldSessionWriteAndANewLoginCannotLeaveLiveAuthority() throws Exception {
        String tokenA = session("a1"), hr = session("hr");
        var barrier = new CyclicBarrier(3);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<?> freeze = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return workspace.execute(hr,"r-freeze","people-freeze-001","people.freeze",
                    json.valueToTree(Map.of("id","EXIT-P1","empNo","SH01351")));
            });
            Future<String> claim = pool.submit(() -> {
                barrier.await(10,TimeUnit.SECONDS);
                try {
                    workspace.execute(tokenA,"r-claim","people-claim-001","people.claim",
                        json.valueToTree(Map.of("id","FA-002")));
                    return "OK";
                } catch (ApiError e) { return e.code(); }
            });
            Future<String> login = pool.submit(() -> {
                barrier.await(10,TimeUnit.SECONDS);
                try { session("b1"); return "OK"; }
                catch (ApiError e) { return e.code(); }
            });
            assertNotNull(freeze.get(15,TimeUnit.SECONDS));
            assertTrue(Set.of("OK","FORBIDDEN","SESSION_EXPIRED").contains(claim.get(15,TimeUnit.SECONDS)));
            assertTrue(Set.of("OK","FORBIDDEN","SESSION_EXPIRED").contains(login.get(15,TimeUnit.SECONDS)));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM oa_session WHERE person_id='p1'",Integer.class));
            assertEquals("STOCK",state("FA-002"));
            expect("SESSION_EXPIRED", () -> workspace.execute(tokenA,"r-replay","people-claim-001","people.claim",
                json.valueToTree(Map.of("id","FA-002"))));
        } finally { pool.shutdownNow(); }
    }
}
