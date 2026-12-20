package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:governance_flow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class GovernanceServiceTest {
    private static final ZoneId SH = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime START = LocalDateTime.of(2026,12,19,10,0);
    private static final Instant NOW = START.atZone(SH).toInstant();

    @TestConfiguration(proxyBeanMethods=false)
    static class FixedClock {
        @Bean @Primary Clock governanceClock() { return Clock.fixed(NOW,SH); }
    }

    @Autowired GovernanceService gov;
    @Autowired WorkspaceService workspace;
    @Autowired PeopleGovernance people;
    @Autowired RecordsGovernance records;
    @Autowired FinanceService finance;
    @Autowired CollabService collab;
    @Autowired Directory directory;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;

    private static void expect(String code, Executable fn) {
        assertEquals(code,assertThrows(ApiError.class,fn).code());
    }
    private Actor actor(String seat) { return directory.require(seat); }
    private GovernanceService later(Duration delay) {
        return new GovernanceService(db,Clock.fixed(NOW.plus(delay),SH),people,records,finance);
    }
    private int count(String sql,Object... args) { return db.queryForObject(sql,Integer.class,args); }
    private String login(String seat) {
        return (String)workspace.session("",seat,true,UUID.randomUUID().toString()).get("token");
    }
    private ObjectNode ref(String id) { return json.createObjectNode().put("id",id); }
    private String run(String seat,String operation,String id) { return run(seat,operation,ref(id)); }
    private String run(String seat,String operation,ObjectNode body) {
        return (String)((Map<?,?>)gov.command(actor(seat),"gov."+operation,body)).get("id");
    }
    private List<GovEntry> entries(String seat) {
        return ((List<?>)gov.view(actor(seat)).get("entries")).stream().map(GovEntry.class::cast).toList();
    }
    private Optional<GovEntry> entry(String seat,String id) {
        return entries(seat).stream().filter(e -> id.equals(e.id())).findFirst();
    }
    private GovEntry policy(String seat) {
        return entries(seat).stream().filter(e -> "COMPLIANCE".equals(e.module())).findFirst().orElseThrow();
    }
    private String status(String id) {
        return db.queryForObject("SELECT status FROM gov_booking WHERE id=?",String.class,id);
    }
    private ObjectNode period(String kind,int from,int to) {
        return ref(kind).put("start",START.plusMinutes(from).toString()).put("end",START.plusMinutes(to).toString());
    }
    private ObjectNode car(int from,int to) {
        return period("CAR",from,to).put("purpose","赴园区设备验收");
    }
    private ObjectNode visit(int from,int to) {
        return period("VISIT",from,to).put("visitor","V001").put("zone","SH-LOBBY");
    }
    private ObjectNode reception(int cents) {
        return period("HOST",0,60).put("amountCents",cents).put("gift","KIT");
    }
    private ObjectNode expense(String id,int cents,String invoice) {
        return ref(id).put("amountCents",cents).put("invoiceNo",invoice);
    }

    @Test
    void portalLayoutIsSeatLocalAndAReplayedToggleDoesNotToggleAgain() {
        String token = login("a1"), key = "gov-hide-team-0001";
        assertEquals(List.of("team","schedule"),gov.view(actor("a1")).get("layout"));
        var first = workspace.execute(token,"r-gov-first",key,"gov.toggle",ref("team"));
        var replay = workspace.execute(token,"r-gov-replay",key,"gov.toggle",ref("team"));
        assertEquals(false,first.get("replayed"));
        assertEquals(true,replay.get("replayed"));
        assertEquals(List.of("schedule"),gov.view(actor("a1")).get("layout"));
        assertEquals(List.of("team","schedule"),gov.view(actor("b1")).get("layout"));
        assertEquals("CLOSED",entry("a1","team").orElseThrow().state());
        assertEquals(1,count("""
            SELECT COUNT(*) FROM oa_outbox o JOIN oa_audit a ON a.event_id=o.id
            WHERE a.event_type='gov.toggle' AND a.assignment_id='a1'
            """));
        expect("KEY_CONFLICT", () -> workspace.execute(token,"r-gov-bad",key,"gov.toggle",ref("schedule")));
        expect("INVALID_INPUT", () -> run("a1","toggle",ref("team").put("seat","b1")));
        expect("INVALID_INPUT", () -> run("a1","toggle","BI-A"));
        run("a1","toggle","team");
        run("a1","toggle","schedule");
        assertEquals(List.of("team"),gov.view(actor("a1")).get("layout"));
        assertEquals(List.of(),gov.view(actor("hr")).get("layout"));
        for (String other : List.of("hr","finance","legal","aud"))
            expect("FORBIDDEN", () -> workspace.execute(login(other),"r-special","gov-special-block",
                "gov.toggle",ref("team")));
    }

    @Test
    void offlineIndicatorsNeitherCrossDepartmentScopeNorFollowLiveTransactions() {
        var assignment = Map.of("ma","BI-A","mb","BI-B","dir","BI-HQ","hr","BI-HR");
        for (var mapping : assignment.entrySet()) {
            var visible = entries(mapping.getKey()).stream().filter(e -> e.id().startsWith("BI-")).toList();
            assertEquals(List.of(mapping.getValue()),visible.stream().map(GovEntry::id).toList());
            assertTrue(visible.get(0).actions().isEmpty());
        }
        for (String other : List.of("a1","a2","b1","b2","legal","finance"))
            assertTrue(entries(other).stream().noneMatch(e -> e.id().startsWith("BI-")));
        GovEntry saved = entry("ma","BI-A").orElseThrow();
        db.update("UPDATE fin_budget SET limit_cents=held_cents+used_cents WHERE dept_id='A'");
        db.update("UPDATE time_lot SET used_minutes=granted_minutes-held_minutes WHERE person_id='p1'");
        assertEquals(saved,entry("ma","BI-A").orElseThrow());
        db.update("UPDATE oa_dept SET branch_id='elsewhere' WHERE id='A'");
        expect("FORBIDDEN", () -> run("a1","toggle","team"));
    }

    private void pass(String seat) {
        String id = policy(seat).id();
        run(seat,"sign",id);
        run(seat,"exam",ref(id).put("answer","B"));
    }
    private void preview(String seat,String doc) { collab.command(actor(seat),"collab.preview",ref(doc)); }

    @Test
    void policyAcknowledgementAndPassingDoNotGrantAnyAdditionalDocumentRights() {
        String id = policy("a1").id();
        expect("FORBIDDEN", () -> run("a1","exam",ref(id).put("answer","B")));
        expect("CONFLICT", () -> run("a1","sign","SEC-01"));
        expect("INVALID_INPUT", () -> run("a1","sign",ref(id).put("person","p1")));
        pass("a1");
        assertEquals("DONE",policy("a1").state());
        assertEquals("OPEN",policy("b1").state());
        expect("CONFLICT", () -> run("a1","sign",id));
        expect("FORBIDDEN", () -> run("a1","exam",ref(id).put("answer","B")));
        expect("DOC_DENIED", () -> preview("a1","review-ma"));
        expect("DOC_DENIED", () -> preview("ma","review-ma"));
        pass("ma");
        preview("ma","review-ma");
        assertTrue(collab.view(actor("ma")).containsKey("preview"));
        expect("DOC_DENIED", () -> preview("ma","review-mb"));
        db.update("UPDATE gov_attempt SET checked_at=? WHERE seat='ma'",NOW.minus(Duration.ofDays(90)));
        assertEquals("PENDING",policy("ma").state());
        assertFalse(collab.view(actor("ma")).containsKey("preview"));
        expect("DOC_DENIED", () -> preview("ma","review-ma"));
        run("ma","exam",ref(id).put("answer","B"));
        preview("ma","review-ma");
        assertEquals(2,count("SELECT COUNT(*) FROM gov_attempt WHERE seat='ma'"));
    }

    @Test
    void failedAttemptsThrottleForOneHourAndInvalidAnswersDoNotConsumeAttempts() {
        String id = policy("ma").id();
        run("ma","sign",id);
        expect("INVALID_INPUT", () -> run("ma","exam",ref(id).put("answer","X")));
        for (int i=0;i<3;i++) run("ma","exam",ref(id).put("answer","A"));
        assertEquals(3,count("SELECT COUNT(*) FROM gov_attempt WHERE seat='ma' AND NOT passed"));
        expect("CONFLICT", () -> run("ma","exam",ref(id).put("answer","B")));
        expect("DOC_DENIED", () -> preview("ma","review-ma"));
        later(Duration.ofHours(1)).command(actor("ma"),"gov.exam",ref(id).put("answer","B"));
        assertFalse(Compliance.passed(db,actor("ma"),NOW));
        assertTrue(Compliance.passed(db,actor("ma"),NOW.plusSeconds(3600)));
        assertFalse(Compliance.passed(db,actor("mb"),NOW.plusSeconds(3600)));
    }

    @Test
    void changedTextAmbiguousVersionsAndReusedSeatsFailClosedForRestrictedPreview() {
        pass("ma");
        String previous = policy("ma").id();
        preview("ma","review-ma");
        db.update("UPDATE gov_policy SET body='修订正文' WHERE version_id='SEC-01'");
        assertNotEquals(previous,policy("ma").id());
        expect("CONFLICT", () -> run("ma","sign",previous));
        assertFalse(collab.view(actor("ma")).containsKey("preview"));
        db.update("INSERT INTO gov_policy VALUES('SEC-02','第二版',TRUE)");
        assertEquals("BLOCKED",policy("ma").state());
        assertTrue(policy("ma").actions().isEmpty());
        expect("CONFLICT", () -> run("ma","sign",previous));
        db.update("UPDATE gov_policy SET current_flag=FALSE WHERE version_id='SEC-01'");
        assertEquals("OPEN",policy("ma").state());
        pass("ma");
        assertEquals(2,count("SELECT COUNT(*) FROM gov_ack WHERE seat='ma'"));
        db.update("UPDATE oa_assignment SET person_id='p5' WHERE id='ma'");
        assertFalse(Compliance.passed(db,actor("ma"),NOW));
        expect("DOC_DENIED", () -> preview("ma","review-ma"));
    }

    @Test
    void applicationOwnerCanSuspendResumeAndValidateExactlyOneMinimalLocalEvent() throws Exception {
        String app = "ERP-LAB";
        for (String other : List.of("ma","mb","hr","finance","legal","a1")) {
            assertTrue(entry(other,app).isEmpty());
            expect("FORBIDDEN", () -> run(other,"probe",app));
        }
        expect("FORBIDDEN", () -> run("dir","disable","UNKNOWN"));
        expect("INVALID_INPUT", () -> run("dir","probe",ref(app).put("payload","sensitive")));
        run("dir","disable",app);
        assertEquals("BLOCKED",entry("dir",app).orElseThrow().state());
        expect("CONFLICT", () -> run("dir","disable",app));
        expect("CONFLICT", () -> run("dir","probe",app));
        run("dir","enable",app);
        run("dir","probe",app);
        expect("CONFLICT", () -> run("dir","probe",app));
        run("dir","disable",app);
        run("dir","enable",app);
        expect("CONFLICT", () -> run("dir","probe",app));
        assertEquals(1,count("SELECT COUNT(*) FROM gov_delivery"));
        JsonNode payload = json.readTree(db.queryForObject("""
            SELECT payload FROM gov_delivery WHERE app_id='ERP-LAB' AND event_key='LAB-001'
            """,String.class));
        assertEquals(json.valueToTree(Map.of("entity","e1","reference","LAB-001")),payload);
    }

    @Test
    void widerFieldOrEventAllowListsAndReassignedOwnershipDisableApplicationCommands() {
        db.update("UPDATE gov_app SET allowed_fields='entity,reference,emp_no'");
        assertTrue(entry("dir","ERP-LAB").isEmpty());
        expect("FORBIDDEN", () -> run("dir","probe","ERP-LAB"));
        db.update("UPDATE gov_app SET allowed_fields='entity,reference',permitted_event='other.event'");
        expect("FORBIDDEN", () -> run("dir","probe","ERP-LAB"));
        db.update("UPDATE gov_app SET permitted_event='voucher.ready',owner_person='p3'");
        expect("FORBIDDEN", () -> run("dir","enable","ERP-LAB"));
        assertEquals(0,count("SELECT COUNT(*) FROM gov_delivery"));
    }

    @Test
    void visitIsRestrictedByAreaHostSeatApproverAndHalfOpenTimeWindow() {
        expect("FORBIDDEN", () -> run("ma","book",visit(0,60)));
        expect("FORBIDDEN", () -> run("a1","book",visit(0,60).put("visitor","V099")));
        expect("FORBIDDEN", () -> run("a1","book",visit(0,60).put("zone","SERVER-ROOM")));
        expect("INVALID_INPUT", () -> run("a1","book",visit(0,60).put("manager","mb")));
        String id = run("a1","book",visit(10,60));
        assertTrue(entry("b1",id).isEmpty());
        assertTrue(entry("mb",id).isEmpty());
        expect("FORBIDDEN", () -> run("a1","authorize",id));
        expect("FORBIDDEN", () -> run("mb","authorize",id));
        run("ma","authorize",id);
        assertTrue(entry("a1",id).orElseThrow().detail().contains("DEMO-"));
        expect("CONFLICT", () -> run("a1","enter",id));
        expect("FORBIDDEN", () -> run("ma","enter",id));
        expect("FORBIDDEN", () -> run("b1","enter",id));
        later(Duration.ofMinutes(10)).command(actor("a1"),"gov.enter",ref(id));
        assertEquals("INSIDE",status(id));
        later(Duration.ofMinutes(61)).command(actor("a1"),"gov.exit",ref(id));
        assertEquals("DONE",status(id));
        expect("CONFLICT", () -> run("a1","exit",id));
        expect("FORBIDDEN", () -> run("a1","expense",expense(id,100,"GOVVIS01")));
        assertEquals(4,count("SELECT COUNT(*) FROM gov_step WHERE booking_id=?",id));
        String expired = run("a1","book",visit(0,60));
        run("ma","authorize",expired);
        var end = later(Duration.ofHours(1));
        expect("FORBIDDEN", () -> end.command(actor("a1"),"gov.enter",ref(expired)));
        String pending = run("a1","book",visit(0,60));
        expect("CONFLICT", () -> end.command(actor("ma"),"gov.authorize",ref(pending)));
        end.command(actor("ma"),"gov.reject",ref(pending));
        assertEquals("REJECTED",status(pending));
    }

    @Test
    void receptionChecksGiftAndSpendingCeilingAndSupportsWithdrawalOfTheLinkedExpense() {
        expect("FORBIDDEN", () -> run("a1","book",reception(100).put("gift","CASH")));
        expect("INVALID_INPUT", () -> run("a1","book",reception(50001)));
        expect("INVALID_INPUT", () -> run("a1","book",reception(0)));
        String id = run("a1","book",reception(50000));
        expect("CONFLICT", () -> run("a1","hosted",id));
        run("ma","authorize",id);
        expect("FORBIDDEN", () -> run("a1","returnCar",ref(id).put("km",20)));
        run("a1","hosted",id);
        expect("INVALID_INPUT", () -> run("a1","expense",expense(id,50001,"GOVHOST001")));
        expect("FORBIDDEN", () -> run("ma","expense",expense(id,1000,"GOVHOST001")));
        int before = count("SELECT held_cents FROM fin_budget WHERE dept_id='A'");
        run("a1","expense",expense(id,12000,"GOVHOST001"));
        String expense = db.queryForObject("SELECT expense_id FROM gov_booking WHERE id=?",String.class,id);
        assertEquals(before+12000,count("SELECT held_cents FROM fin_budget WHERE dept_id='A'"));
        finance.command(actor("a1"),"finance.decide",ref(expense).put("decision","WITHDRAW"));
        assertEquals(before,count("SELECT held_cents FROM fin_budget WHERE dept_id='A'"));
        assertEquals(0,count("SELECT COUNT(*) FROM fin_invoice WHERE request_id=?",expense));
        assertEquals("WITHDRAWN",db.queryForObject("SELECT status FROM fin_request WHERE id=?",String.class,expense));
    }

    @Test
    void carRejectAndWithdrawReleaseCapacityWithoutAffectingAdjacentReservations() {
        for (var body : List.of(car(-16,10),car(0,0),car(60,30),car(0,1441),car(86401,86500)))
            expect("INVALID_INPUT", () -> run("a1","book",body));
        String a = run("a1","book",car(0,60));
        String adjacent = run("b2","book",car(60,120));
        expect("CONFLICT", () -> run("b2","book",car(30,90)));
        expect("FORBIDDEN", () -> run("b1","withdraw",a));
        expect("FORBIDDEN", () -> run("ma","withdraw",a));
        run("a1","withdraw",a);
        assertEquals("WITHDRAWN",status(a));
        String retry = run("b2","book",car(0,60));
        run("mb","reject",retry);
        assertEquals("REJECTED",status(retry));
        run("a2","book",car(0,60));
        run("mb","authorize",adjacent);
        expect("CONFLICT", () -> run("b2","withdraw",adjacent));
        expect("CONFLICT", () -> run("b2","returnCar",ref(adjacent).put("km",15)));
        expect("CONFLICT", () -> run("a1","book",car(60,100)));
    }

    @Test
    void replacementManagerOrChangedWorkerIdentityCannotInheritOldBookings() {
        String id = run("a1","book",car(0,60));
        db.update("UPDATE oa_assignment SET person_id='p5' WHERE id='ma'");
        assertTrue(entry("ma",id).isEmpty());
        expect("FORBIDDEN", () -> run("ma","authorize",id));
        db.update("UPDATE oa_assignment SET person_id='p2' WHERE id='ma'");
        db.update("UPDATE oa_person SET emp_no='SH09999' WHERE id='p1'");
        expect("FORBIDDEN", () -> run("a1","withdraw",id));
        expect("FORBIDDEN", () -> run("ma","authorize",id));
        assertEquals("PENDING",status(id));
    }

    @Test
    void carReturnRecordsMileageExactlyOnceAndBindsTheExpenseToTheOriginalDepartmentAndInvoice() {
        String id = run("a1","book",car(0,60));
        run("ma","authorize",id);
        expect("CONFLICT", () -> run("a1","expense",expense(id,5400,"GOVCAR0099")));
        expect("INVALID_INPUT", () -> run("a1","returnCar",ref(id).put("km",2501)));
        expect("FORBIDDEN", () -> run("b1","returnCar",ref(id).put("km",87)));
        run("a1","returnCar",ref(id).put("km",87));
        expect("CONFLICT", () -> run("a1","returnCar",ref(id).put("km",87)));
        assertEquals(12087,count("SELECT odometer FROM gov_vehicle WHERE id='SH-01'"));
        expect("INVALID_INPUT", () -> run("a1","expense",expense(id,100001,"GOVCAR0099")));
        expect("FORBIDDEN", () -> run("b1","expense",expense(id,5400,"GOVCAR0099")));
        expect("INVOICE_TAKEN", () -> run("a1","expense",expense(id,5400,"OA20260185")));
        assertEquals("DONE",status(id));
        int held = count("SELECT held_cents FROM fin_budget WHERE dept_id='A'");
        run("a1","expense",expense(id,5400,"GOVCAR0099"));
        assertEquals("FILED",status(id));
        assertEquals(1,count("""
            SELECT COUNT(*) FROM gov_booking b JOIN fin_request f ON b.expense_id=f.id
              JOIN fin_invoice i ON i.request_id=f.id
             WHERE b.id=? AND b.km=87 AND f.kind='EXPENSE' AND f.status='PENDING'
               AND f.applicant='a1' AND f.applicant_person='p1' AND f.dept_id='A'
               AND f.amount_cents=5400 AND f.invoice_tail='0099' AND i.invoice_key='GOVCAR0099'
            """,id));
        assertEquals(held+5400,count("SELECT held_cents FROM fin_budget WHERE dept_id='A'"));
        expect("CONFLICT", () -> run("a1","expense",expense(id,900,"GOVCAR0100")));
        assertEquals(4,count("SELECT COUNT(*) FROM gov_step WHERE booking_id=?",id));
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    void commandRollbackRestoresVehicleBudgetInvoiceAuditAndOutboxTogether() {
        String owner = login("a1"), manager = login("ma");
        int held = count("SELECT held_cents FROM fin_budget WHERE dept_id='A'");
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var request = workspace.execute(owner,"gv-tx-1","gov-atomic-book","gov.book",car(0,60));
            String id = json.valueToTree(request.get("result")).get("id").asText();
            workspace.execute(manager,"gv-tx-2","gov-atomic-authorize","gov.authorize",ref(id));
            workspace.execute(owner,"gv-tx-3","gov-atomic-return","gov.returnCar",ref(id).put("km",45));
            workspace.execute(owner,"gv-tx-4","gov-atomic-expense","gov.expense",expense(id,4200,"GOVTX001"));
            assertEquals(held+4200,count("SELECT held_cents FROM fin_budget WHERE dept_id='A'"));
            assertEquals(4,count("SELECT COUNT(*) FROM oa_audit a JOIN oa_outbox o ON a.event_id=o.id WHERE a.request_id LIKE 'gv-tx-%'"));
            assertEquals(12045,count("SELECT odometer FROM gov_vehicle WHERE id='SH-01'"));
            status.setRollbackOnly();
        });
        assertEquals(held,count("SELECT held_cents FROM fin_budget WHERE dept_id='A'"));
        assertEquals(12000,count("SELECT odometer FROM gov_vehicle WHERE id='SH-01'"));
        assertEquals(0,count("SELECT COUNT(*) FROM gov_booking"));
        assertEquals(0,count("SELECT COUNT(*) FROM gov_step"));
        assertEquals(0,count("SELECT COUNT(*) FROM fin_invoice WHERE invoice_key='GOVTX001'"));
        assertEquals(0,count("SELECT COUNT(*) FROM oa_audit WHERE request_id LIKE 'gv-tx-%'"));
        assertEquals(0,count("SELECT COUNT(*) FROM oa_command WHERE retry_key LIKE 'gov-atomic-%'"));
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode=DirtiesContext.MethodMode.AFTER_METHOD)
    void competingDepartmentsCannotOverbookTheSameVehicle() throws Exception {
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (String seat : List.of("a1","b2")) {
                String token = login(seat);
                futures.add(pool.submit(() -> {
                    barrier.await(10,TimeUnit.SECONDS);
                    try {
                        workspace.execute(token,"gv-race-"+seat,"gov-book-race-"+seat,"gov.book",car(0,60));
                        return "OK";
                    } catch (ApiError e) { return e.code(); }
                }));
            }
            var results = new HashSet<String>();
            for (var future : futures) results.add(future.get(15,TimeUnit.SECONDS));
            assertEquals(Set.of("OK","CONFLICT"),results);
            assertEquals(1,count("SELECT COUNT(*) FROM gov_booking WHERE resource_id='SH-01' AND status='PENDING'"));
            assertEquals(1,count("SELECT COUNT(*) FROM gov_step WHERE transition='PENDING'"));
            assertEquals(1,count("SELECT COUNT(*) FROM oa_command WHERE retry_key LIKE 'gov-book-race-%'"));
            assertEquals(1,count("SELECT COUNT(*) FROM oa_audit a JOIN oa_outbox o ON a.event_id=o.id WHERE a.request_id LIKE 'gv-race-%'"));
        } finally { pool.shutdownNow(); }
    }
}
