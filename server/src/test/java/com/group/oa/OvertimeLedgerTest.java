package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:ot_ledger;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class OvertimeLedgerTest {
    private static final ZoneId SH = ZoneId.of("Asia/Shanghai");
    private static final LocalDate DAY = LocalDate.of(2026,12,19);
    private static Clock at(LocalDate day) {
        return Clock.fixed(day.atTime(10,0).atZone(SH).toInstant(),SH);
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class FixedClock {
        @Bean @Primary Clock ledgerTestClock() { return at(DAY); }
    }

    @Autowired OvertimeLedger ledger;
    @Autowired OvertimeService overtime;
    @Autowired OvertimeRules rules;
    @Autowired TimeService time;
    @Autowired Directory directory;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    private Actor actor(String seat) { return directory.require(seat); }
    private static void expect(String code, Executable fn) {
        assertEquals(code,assertThrows(ApiError.class,fn).code());
    }
    private String ot(String seat, String operation, Map<String,?> body) {
        var result = (Map<?,?>)overtime.command(actor(seat),"overtime."+operation,json.valueToTree(body));
        return (String)result.get("id");
    }
    private String submit(String seat, int daysAgo) {
        String incident = "P0-"+seat+"-"+daysAgo;
        var src = ledger.sources(actor(seat)).stream().filter(s -> incident.equals(s.get("id"))).findFirst().orElseThrow();
        return ot(seat,"apply",Map.of("mode","EMERGENCY","sourceId",incident,"start",src.get("start"),
            "end",src.get("end"),"reason","恢复分部连接"));
    }
    private String ready(String seat, int daysAgo) {
        String id = submit(seat,daysAgo);
        for (String approver : List.of(actor(seat).managerId(),"dir"))
            ot(approver,"decide",Map.of("id",id,"decision","APPROVE"));
        ot(seat,"verify",Map.of("id",id));
        if (daysAgo == 2)
            ot("hr","review",Map.of("id",id,"decision","ACCEPT","reason","核对现场处置记录"));
        assertEquals("READY",db.queryForObject("SELECT stage FROM ot_request WHERE id=?",String.class,id));
        return id;
    }
    private void settle(String seat, String id, String target) {
        ot(seat,"settle",Map.of("id",id,"destination",target));
    }
    private void close(String period) { ot("dir","close",Map.of("period",period)); }
    private int count(String query,Object... params) { return db.queryForObject(query,Integer.class,params); }
    private String compLeave(String seat, LocalDate day) {
        Map<?,?> result = (Map<?,?>)time.command(actor(seat),"time.apply",
            json.valueToTree(Map.of("date",day.toString(),"period","AM","kind","COMP")));
        return (String)result.get("id");
    }
    private void vote(String seat, String id, String decision) {
        time.command(actor(seat),"time.decide",json.valueToTree(Map.of("id",id,"decision",decision)));
    }
    private List<Map<String,Object>> annual() {
        return db.queryForList("SELECT * FROM time_lot WHERE person_id='p1' AND lot_kind='ANNUAL' ORDER BY id");
    }

    @Test
    void twoCompLotsConsumeEarliestExpiryOnlyAfterBothManagerVotesAndNeverTouchAnnualLeave() {
        var before = annual();
        String shortWork = ready("b1",2);
        settle("b1",shortWork,"COMP");
        assertEquals(90,ledger.compMinutes("p1"));
        assertEquals(90,count("SELECT used_min FROM ot_budget WHERE dept_id='B'"));
        assertEquals(0,count("SELECT held_min FROM ot_budget WHERE dept_id='B'"));
        assertEquals(120,count("SELECT reserved FROM ot_cost WHERE request_id=?",shortWork));
        assertEquals(90,count("SELECT posted FROM ot_cost WHERE request_id=?",shortWork));
        expect("TIME_INSUFFICIENT", () -> compLeave("a1",DAY.plusDays(8)));
        settle("a1",ready("a1",1),"COMP");
        assertEquals(270,ledger.compMinutes("p1"));
        // Distinguish expiry dates explicitly even though both postings use the same fixed clock.
        db.update("UPDATE time_lot SET expires_on=? WHERE source_ot=?",DAY.plusDays(60),shortWork);
        String rejected = compLeave("b1",DAY.plusDays(8));
        assertEquals(90,ledger.compMinutes("p1"));
        assertEquals(2,count("SELECT COUNT(*) FROM time_allocation WHERE leave_id=?",rejected));
        vote("ma",rejected,"APPROVE");
        assertEquals(180,time.view(actor("a1")).get("compHeldMinutes"));
        assertEquals(0,time.view(actor("a1")).get("compUsedMinutes"));
        vote("mb",rejected,"REJECT");
        assertEquals(270,ledger.compMinutes("p1"));
        String approved = compLeave("a1",DAY.plusDays(8));
        vote("mb",approved,"APPROVE");
        vote("ma",approved,"APPROVE");
        assertEquals(90,count("SELECT used_minutes FROM time_lot WHERE source_ot=?",shortWork));
        assertEquals(180,time.view(actor("b1")).get("compUsedMinutes"));
        assertEquals(0,time.view(actor("a1")).get("compHeldMinutes"));
        assertEquals(90,ledger.compMinutes("p1"));
        assertEquals(before,annual());
    }

    @Test
    void closedMonthNeverReopensAndLateGrantsRespectBothEdgesOfTheAvailabilityWindow() {
        String id = ready("a1",1);
        assertEquals("2026-12",ledger.openPeriod());
        assertFalse(ledger.canClose(actor("ma")));
        expect("FORBIDDEN", () -> ot("ma","close",Map.of("period","2026-12")));
        expect("OT_CLOSED", () -> close("2027-01"));
        close("2026-12");
        assertFalse(ledger.canClose(actor("dir")));
        expect("OT_CLOSED", () -> close("2026-12"));
        expect("OT_CLOSED", () -> close("2027-01"));
        settle("a1",id,"COMP");
        assertEquals("2027-01",ledger.period(id));
        assertEquals("2026-12",db.queryForObject("SELECT work_month FROM ot_post WHERE request_id=?",String.class,id));
        assertEquals(0,count("SELECT post_count FROM ot_close WHERE pay_month='2026-12'"));
        assertEquals(0,ledger.compMinutes("p1"));
        LocalDate from = LocalDate.of(2027,1,1);
        assertEquals(from,db.queryForObject("SELECT valid_from FROM time_lot WHERE source_ot=?",LocalDate.class,id));
        assertEquals(from.plusDays(89),db.queryForObject("SELECT expires_on FROM time_lot WHERE source_ot=?",LocalDate.class,id));
        assertEquals(180,new OvertimeLedger(db,at(from),rules).compMinutes("p1"));
        assertEquals(180,new OvertimeLedger(db,at(from.plusDays(89)),rules).compMinutes("p1"));
        assertEquals(0,new OvertimeLedger(db,at(from.plusDays(90)),rules).compMinutes("p1"));
        expect("TIME_INSUFFICIENT", () -> compLeave("a1",from.minusDays(1)));
        expect("TIME_INSUFFICIENT", () -> compLeave("a1",from.plusDays(90)));
        assertNotNull(compLeave("b1",from));
    }

    @Test
    void payPreservesOriginalWorkDayAndFrozenRateEvenWhenPostedAfterClose() {
        String id = ready("b1",2);
        db.update("UPDATE ot_policy SET work_rate=9999 WHERE id='SH-EMPLOYEE-1'");
        close("2026-12");
        settle("b1",id,"PAY");
        assertEquals("2027-01",ledger.period(id));
        assertEquals(1,count("""
            SELECT COUNT(*) FROM ot_pay_input WHERE request_id=? AND line_no=1 AND work_day=?
            AND kind='WORK' AND minutes=90 AND rate_milli=1500 AND destination='PAY'
            """,id,DAY.minusDays(2)));
        assertEquals(0,count("SELECT COUNT(*) FROM time_lot WHERE source_ot=?",id));
        assertEquals(0,ledger.compMinutes("p1"));
        assertEquals(0,count("SELECT pay_minutes FROM ot_close WHERE pay_month='2026-12'"));
        assertEquals(90,count("SELECT used_min FROM ot_budget WHERE dept_id='B'"));
        assertEquals(0,count("SELECT used_min FROM ot_budget WHERE dept_id='A'"));
    }

    @Test
    void onlyVerifiedOwnerCanPostAndDatabaseRejectsDuplicateOrWrongDestinationOutputs() {
        String pay = ready("a1",1), comp = ready("b1",2);
        expect("FORBIDDEN", () -> settle("b1",pay,"PAY"));
        expect("INVALID_INPUT", () -> ot("a1","settle",Map.of("id",pay,"destination","PAY","minutes",900)));
        expect("OT_DESTINATION", () -> ledger.settle(pay,actor("a1"),"PAY",179));
        expect("OT_DESTINATION", () -> ledger.settle(pay,actor("b1"),"PAY",180));
        settle("a1",pay,"PAY");
        settle("b1",comp,"COMP");
        expect("CONFLICT", () -> settle("a1",pay,"PAY"));
        expect("CONFLICT", () -> settle("b1",comp,"PAY"));
        assertThrows(DataIntegrityViolationException.class, () -> db.update("""
            INSERT INTO ot_post SELECT * FROM ot_post WHERE request_id=?
            """,pay));
        assertThrows(DataIntegrityViolationException.class, () -> db.update("""
            INSERT INTO ot_pay_input SELECT * FROM ot_pay_input WHERE request_id=?
            """,pay));
        assertThrows(DataIntegrityViolationException.class, () -> db.update("""
            INSERT INTO ot_pay_input(request_id,line_no,work_day,kind,minutes,rate_milli)
            VALUES (?,1,?,'WORK',90,1500)
            """,comp,DAY.minusDays(2)));
        for (String source : List.of(pay,comp))
            assertThrows(DataIntegrityViolationException.class, () -> db.update("""
                INSERT INTO time_lot(id,person_id,valid_from,expires_on,granted_at,granted_minutes,lot_kind,source_ot)
                VALUES (?,'p1',?,?,?,?,'COMP',?)
                """,UUID.randomUUID().toString(),DAY,DAY.plusDays(89),at(DAY).instant(),source.equals(pay)?180:90,source));
        assertEquals(2,count("SELECT COUNT(*) FROM ot_post"));
        assertEquals(1,count("SELECT COUNT(*) FROM ot_pay_input"));
        assertEquals(1,count("SELECT COUNT(*) FROM time_lot WHERE lot_kind='COMP'"));
    }

    @Test
    void warningsAreLimitedToTheReportingLineAndAppointedHrAndExpireWhenTheClaimIsReleased() {
        String id = submit("a1",1);
        var alerts = ledger.warnings(actor("ma"));
        assertEquals(1,alerts.size());
        assertEquals(List.of("DAY_NEAR_LIMIT"),alerts.get(0).flags());
        assertEquals(actor("a1").deptName(),alerts.get(0).deptName());
        assertFalse(json.valueToTree(alerts).toString().contains("恢复分部连接"));
        assertEquals(alerts,ledger.warnings(actor("hr")));
        for (String other : List.of("mb","a1","b1","a2","dir","aud"))
            assertTrue(ledger.warnings(actor(other)).isEmpty(),other);
        db.update("DELETE FROM ot_reviewer WHERE assignment_id='hr'");
        assertTrue(ledger.warnings(actor("hr")).isEmpty());
        Actor original = actor("ma");
        db.update("UPDATE oa_assignment SET dept_id='B' WHERE id='ma'");
        assertTrue(ledger.warnings(actor("ma")).isEmpty());
        assertTrue(ledger.warnings(original).isEmpty());
        db.update("UPDATE oa_assignment SET dept_id='A' WHERE id='ma'");
        db.update("UPDATE oa_assignment SET person_id='p5' WHERE id='ma'");
        assertTrue(ledger.warnings(actor("ma")).isEmpty());
        db.update("UPDATE oa_assignment SET person_id='p2' WHERE id='ma'");
        ot("a1","decide",Map.of("id",id,"decision","WITHDRAW"));
        assertTrue(ledger.warnings(actor("ma")).isEmpty());
    }

    private List<String> race(List<Runnable> jobs) throws Exception {
        var start = new CyclicBarrier(jobs.size());
        var workers = Executors.newFixedThreadPool(jobs.size());
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (Runnable job : jobs) futures.add(workers.submit(() -> {
                start.await(12,TimeUnit.SECONDS);
                try { job.run(); return "OK"; }
                catch (ApiError e) { return e.code(); }
            }));
            List<String> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(15,TimeUnit.SECONDS));
            return results;
        } finally { workers.shutdownNow(); }
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode=DirtiesContext.MethodMode.AFTER_METHOD)
    void concurrentDestinationsForTheSameRequestHaveExactlyOneWinner() throws Exception {
        String id = ready("a1",1);
        var results = race(List.of(() -> settle("a1",id,"PAY"),() -> settle("a1",id,"COMP")));
        assertEquals(Set.of("OK","CONFLICT"),new HashSet<>(results));
        assertEquals(1,count("SELECT COUNT(*) FROM ot_post WHERE request_id=?",id));
        assertEquals(1,count("SELECT COUNT(*) FROM ot_pay_input WHERE request_id=?",id)
            + count("SELECT COUNT(*) FROM time_lot WHERE source_ot=?",id));
        assertEquals(180,count("SELECT used_min FROM ot_budget WHERE dept_id='A'"));
        assertEquals(0,count("SELECT held_min FROM ot_budget WHERE dept_id='A'"));
        assertEquals(results.get(0).equals("OK")?"PAY":"COMP",
            db.queryForObject("SELECT stage FROM ot_request WHERE id=?",String.class,id));
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode=DirtiesContext.MethodMode.AFTER_METHOD)
    void closeRacingBothDestinationsSnapshotsExactlyThePostingsThatMadeTheCutoff() throws Exception {
        String pay = ready("a1",1), comp = ready("b1",2);
        var results = race(List.of(() -> settle("a1",pay,"PAY"), () -> settle("b1",comp,"COMP"),
            () -> close("2026-12"), () -> close("2026-12")));
        assertEquals(List.of("OK","OK"),results.subList(0,2));
        assertEquals(Set.of("OK","OT_CLOSED"),new HashSet<>(results.subList(2,4)));
        assertEquals("2027-01",ledger.openPeriod());
        assertEquals(1,count("SELECT COUNT(*) FROM ot_close"));
        assertEquals(2,count("SELECT COUNT(*) FROM ot_post WHERE pay_month IN ('2026-12','2027-01')"));
        assertEquals(270,count("SELECT SUM(minutes) FROM ot_post"));
        assertEquals(count("SELECT COUNT(*) FROM ot_post WHERE pay_month='2026-12'"),
            count("SELECT post_count FROM ot_close WHERE pay_month='2026-12'"));
        assertEquals("2026-12".equals(ledger.period(pay))?180:0,count("SELECT pay_minutes FROM ot_close"));
        assertEquals("2026-12".equals(ledger.period(comp))?90:0,count("SELECT comp_minutes FROM ot_close"));
        assertEquals("2026-12".equals(ledger.period(comp))?90:0,ledger.compMinutes("p1"));
        assertEquals(0,count("SELECT SUM(held_min) FROM ot_budget"));
    }
}
