package com.group.oa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:overtime_policy_tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class OvertimePolicyTest {
    @Autowired OvertimeRules rules;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;
    private static final ZoneId SH = ZoneId.of("Asia/Shanghai");

    private Actor actor(String seat) { return directory.require(seat); }
    private static Instant sh(String local) { return LocalDateTime.parse(local).atZone(SH).toInstant(); }
    private static void expect(String code, Executable action) {
        assertEquals(code, assertThrows(ApiError.class, action).code());
    }

    private String request(Actor worker, Instant start, Instant end, String source, OvertimeRules.Plan plan) {
        String id = "test-" + UUID.randomUUID();
        db.update("""
            INSERT INTO ot_request(id,person_id,assignment_id,emp_no,worker_name,worker_role,dept_id,dept_name,
                entity_id,branch_id,manager_id,mode,reason,source_id,start_at,end_at,created_at,
                requested_minutes,can_comp,can_pay,plan_flags,stage,progress)
            VALUES (?,?,?,?,?,?,?,?,'e1','sh',?,?,'测试',?,?,?,?,?,?,?,?,'WAIT_VERIFY','MANAGER')
            """, id, worker.personId(), worker.assignmentId(), worker.empNo(), worker.name(), worker.role(),
            worker.deptId(), worker.deptName(), worker.managerId(), source == null ? "PLAN" : "EMERGENCY",
            source, start, end, start.minusSeconds(3600), plan.minutes(), plan.canComp(), plan.canPay(),
            String.join(",", plan.flags()));
        return id;
    }

    private String reserve(String seat, Instant start, Instant end, String source) {
        Actor worker = actor(seat);
        var plan = rules.plan(worker, start, end);
        String id = request(worker, start, end, source, plan);
        rules.reserve(id, worker, plan);
        return id;
    }

    private void stamp(String seat, String direction, Instant at) {
        Actor worker = actor(seat);
        db.update("""
            INSERT INTO time_punch(id,person_id,shift_day,shift_code,direction,assignment_id,punched_at)
            VALUES (?,?,?,'STD',?,?,?)
            """, UUID.randomUUID().toString(), worker.personId(), at.atZone(SH).toLocalDate(), direction, seat, at);
    }

    private void site(String seat, String source, Instant from, Instant to) {
        db.update("INSERT INTO ot_site_evidence VALUES (?,?,?,?,?,?)",
            UUID.randomUUID().toString(), actor(seat).personId(), seat, source, from, to);
    }

    @Test
    void calendarAndRosterOverrideWeeklyPatternAndVersionStaysFrozen() {
        var worker = actor("a1");
        Instant holiday = sh("2025-01-01T10:00");
        var plan = rules.plan(worker, holiday, holiday.plusSeconds(3600));
        assertFalse(plan.canComp());
        assertTrue(plan.canPay());
        assertTrue(plan.flags().contains("HOLIDAY"));
        String id = reserve("a1", holiday, holiday.plusSeconds(3600), null);
        db.update("UPDATE ot_policy SET holiday_rate=1900 WHERE id='SH-EMPLOYEE-1'");
        assertEquals(3000, rules.parts(id).get(0).rateMilli());
        assertEquals("SH-EMPLOYEE-1", db.queryForObject(
            "SELECT policy_id FROM ot_slice WHERE request_id=?", String.class, id));
        Instant makeup = sh("2025-01-04T10:00");
        expect("OT_SHIFT", () -> rules.plan(worker, makeup, makeup.plusSeconds(1800)));
        Instant weekend = sh("2025-01-05T10:00");
        assertEquals("REST", rules.plan(worker, weekend, weekend.plusSeconds(1800)).parts().get(0).kind());
        db.update("INSERT INTO ot_roster_day VALUES ('a1',DATE '2025-01-05',1,?,?)",
            weekend, weekend.plusSeconds(3600));
        expect("OT_SHIFT", () -> rules.plan(worker, weekend, weekend.plusSeconds(1800)));
        db.update("UPDATE ot_profile SET grade_code='UNCONFIGURED' WHERE id='a1'");
        expect("OT_POLICY", () -> rules.plan(worker, weekend, weekend.plusSeconds(1800)));
    }

    @Test
    void localDayAndDaylightSavingUseElapsedInstants() {
        db.update("""
            UPDATE ot_profile SET country_code='US',region_code='CA',zone_id='America/Los_Angeles',
                work_system='SHIFT' WHERE id='b2'
            """);
        Actor worker = actor("b2");
        assertEquals(ZoneId.of("America/Los_Angeles"), rules.zone(worker));
        var spring = rules.plan(worker, Instant.parse("2025-03-09T09:00:00Z"), Instant.parse("2025-03-09T10:00:00Z"));
        assertEquals(60, spring.minutes());
        assertFalse(spring.canComp());
        var fall = rules.plan(worker, Instant.parse("2025-11-02T08:00:00Z"), Instant.parse("2025-11-02T09:00:00Z"));
        assertEquals(60, fall.minutes());
        var split = rules.plan(worker, Instant.parse("2025-07-04T06:30:00Z"), Instant.parse("2025-07-04T08:30:00Z"));
        assertEquals(List.of(new OvertimeRules.Part(LocalDate.of(2025,7,3), "WORK", 30, 1250),
            new OvertimeRules.Part(LocalDate.of(2025,7,4), "HOLIDAY", 90, 2000)), split.parts());
        assertTrue(split.flags().containsAll(List.of("CROSS_DAY", "HOLIDAY")));
    }

    @Test
    void punchFractionsDoNotCreateExtraRiskCapacity() {
        Instant start = sh("2025-02-17T19:00");
        Instant end = start.plusSeconds(3600);
        String id = reserve("a1", start, end, null);
        assertEquals(List.of("MISSING_PUNCH"), rules.verify(id, actor("a1"), start, end).flags());
        expect("CONFLICT", () -> rules.confirm(id));
        stamp("b1", "IN", start.plusSeconds(10));
        stamp("a1", "OUT", end);
        var check = rules.verify(id, actor("a1"), start, end);
        assertEquals(59, check.minutes());
        assertTrue(check.flags().contains("PARTIAL_PUNCH"));
        rules.confirm(id);
        assertEquals(59, rules.parts(id).get(0).minutes());
        OvertimeRules at = new OvertimeRules(db, Clock.fixed(end.plusSeconds(3600), SH));
        assertEquals(60, at.monthMinutes("p1"));
        expect("OT_LIMIT", () -> rules.plan(actor("b1"), end, end.plusSeconds(121 * 60)));
        expect("INVALID_INPUT", () -> rules.plan(actor("b1"), end.plusSeconds(1), end.plusSeconds(120)));
        assertTrue(rules.plan(actor("b1"), end, end.plusSeconds(120 * 60)).flags().contains("DAY_NEAR_LIMIT"));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM ot_observation WHERE request_id=?", Integer.class, id));
    }

    @Test
    void siteProofIsSeatAndIncidentBoundAndOverlapsAreCountedOnce() {
        Instant start = sh("2025-04-30T23:00");
        Instant end = sh("2025-05-01T01:00");
        String id = reserve("a1", start, end, "P0-1");
        site("b1", "P0-1", start, end);
        site("a1", "P0-2", start, end);
        assertEquals(0, rules.verify(id, actor("a1"), start, end).minutes());
        site("a1", "P0-1", start.plusSeconds(1800), end.minusSeconds(1800));
        site("a1", "P0-1", start.plusSeconds(3300), end.minusSeconds(2700));
        expect("FORBIDDEN", () -> rules.verify(id, actor("b1"), start, end));
        var check = rules.verify(id, actor("a1"), start, end);
        assertEquals(60, check.minutes());
        assertEquals(120, rules.parts(id).stream().mapToInt(OvertimeRules.Part::minutes).sum());
        rules.confirm(id);
        assertEquals(List.of(30,30), rules.parts(id).stream().map(OvertimeRules.Part::minutes).toList());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM ot_occupied WHERE request_id=?", Integer.class, id));
        expect("CONFLICT", () -> rules.release(id));
    }

    @Test
    void malformedAndNonOverlappingPunchesNeverBecomePayableAndVoidRetainsEvidence() {
        Instant start = sh("2025-02-18T19:00");
        Instant end = start.plusSeconds(3600);
        String id = reserve("a1", start, end, null);
        stamp("a1", "IN", end);
        stamp("a1", "OUT", start);
        assertTrue(rules.verify(id, actor("a1"), start, end).flags().contains("INVALID_PUNCH"));
        db.update("UPDATE time_punch SET punched_at=? WHERE person_id='p1' AND direction='OUT' AND shift_day=?",
            end.plusSeconds(600), start.atZone(SH).toLocalDate());
        assertTrue(rules.verify(id, actor("a1"), start, end).flags().contains("NO_OVERLAP"));
        db.update("UPDATE time_punch SET punched_at=? WHERE person_id='p1' AND direction='IN' AND shift_day=?",
            start, start.atZone(SH).toLocalDate());
        assertTrue(rules.verify(id, actor("a1"), start, end).flags().contains("EXCESS_PUNCH"));
        rules.release(id);
        assertEquals(0, db.queryForObject("SELECT count(*) FROM ot_occupied WHERE request_id=?", Integer.class, id));
        assertEquals(3, db.queryForObject("SELECT count(*) FROM ot_observation WHERE request_id=?", Integer.class, id));
    }

    @Test
    void pendingLeaveReservesTheSamePersonsTimeAcrossAssignments() {
        db.update("""
            INSERT INTO time_leave(id,person_id,assignment_id,leave_day,segment,requested_minutes,
                policy_code,status,created_at) VALUES ('fixture','p1','a1',DATE '2025-01-05','AM',180,
                'FEFO-STD-1','PENDING',?)
            """, sh("2025-01-03T09:00"));
        expect("OT_OVERLAP", () -> rules.plan(actor("b1"), sh("2025-01-05T10:00"), sh("2025-01-05T11:00")));
        assertEquals(60, rules.plan(actor("b1"), sh("2025-01-05T12:00"), sh("2025-01-05T13:00")).minutes());
    }

    @Test
    void restrictedJobsAndMinimumDurationDoNotRoundUpRealTime() {
        Instant start = sh("2025-04-23T19:00"), end = start.plusSeconds(1860);
        Actor worker = actor("a1");
        db.update("UPDATE ot_policy_conditions SET application_allowed=FALSE WHERE policy_id='SH-EMPLOYEE-1'");
        assertFalse(rules.allowsApplication(worker));
        expect("OT_RESTRICTED", () -> rules.plan(worker, start, end));
        db.update("UPDATE ot_policy_conditions SET application_allowed=TRUE,minimum_minutes=30 WHERE policy_id='SH-EMPLOYEE-1'");
        assertTrue(rules.allowsApplication(worker));
        expect("OT_MINIMUM", () -> rules.plan(worker, start, start.plusSeconds(1740)));
        String id = reserve("a1", start, end, "P0-SHORT");
        db.update("UPDATE ot_policy_conditions SET minimum_minutes=1 WHERE policy_id='SH-EMPLOYEE-1'");
        site("a1", "P0-SHORT", start, start.plusSeconds(1799));
        var check = rules.verify(id, worker, start, end);
        assertEquals(29, check.minutes());
        assertTrue(check.flags().contains("BELOW_MINIMUM"));
        assertEquals(1799000000L, db.queryForObject(
            "SELECT covered_micros FROM ot_observation WHERE request_id=?", Long.class, id));
        rules.confirm(id);
        assertEquals(29, rules.parts(id).get(0).minutes());
    }

    @Test
    void frozenBreakWindowsDeductOnlyOverlappingEvidenceOnce() {
        Instant start = sh("2025-05-17T19:00"), end = start.plusSeconds(3600);
        db.update("INSERT INTO ot_policy_break VALUES ('SH-EMPLOYEE-1',?,?),('SH-EMPLOYEE-1',?,?)",
            start.plusSeconds(600), start.plusSeconds(1800), start.plusSeconds(1200), start.plusSeconds(2400));
        String id = reserve("a1", start, end, "P0-BREAK");
        db.update("DELETE FROM ot_policy_break WHERE policy_id='SH-EMPLOYEE-1'");
        site("a1", "P0-BREAK", start, start.plusSeconds(1200));
        site("a1", "P0-BREAK", start.plusSeconds(1800), end);
        var check = rules.verify(id, actor("a1"), start, end);
        assertEquals(30, check.minutes());
        assertTrue(check.flags().containsAll(List.of("MEAL_DEDUCTED","PARTIAL_PUNCH")));
        assertEquals(3000000000L, db.queryForObject(
            "SELECT actual_micros FROM ot_observation WHERE request_id=?", Long.class, id));
        rules.confirm(id);
        assertEquals(2, db.queryForObject("SELECT count(*) FROM ot_occupied WHERE request_id=?", Integer.class, id));
        assertEquals(30, rules.parts(id).get(0).minutes());
    }

    @Test
    void explicitShiftsAcrossSeatsAndOverlappingPolicyProfilesFailClosed() {
        Instant start = sh("2025-05-17T19:00"), end = start.plusSeconds(3600);
        db.update("INSERT INTO ot_roster_day VALUES ('b1',DATE '2025-05-17',1,?,?)", start, end);
        expect("OT_SHIFT", () -> rules.plan(actor("a1"), start, end));
        db.update("""
            INSERT INTO ot_profile(id,assignment_id,person_id,dept_id,role_code,country_code,region_code,
                zone_id,job_code,grade_code,work_system,effective_at)
            SELECT 'duplicate',assignment_id,person_id,dept_id,role_code,country_code,region_code,
                zone_id,job_code,grade_code,work_system,? FROM ot_profile WHERE id='a1'
            """, end.plusSeconds(600));
        expect("OT_POLICY", () -> rules.plan(actor("a1"), end, end.plusSeconds(1800)));
    }

    @Test
    void weeklyAndMonthlyCapsAggregateAllSeatsAndReleaseRefreshesRisk() {
        String last = null;
        for (int week = 0; week < 3; week++) {
            for (int day = 0; day < 4; day++) {
                Instant start = sh("2025-08-04T19:00").plus(Duration.ofDays(week * 7L + day));
                last = reserve(day % 2 == 0 ? "a1" : "b1", start, start.plusSeconds(180 * 60), null);
            }
            Instant extra = sh("2025-08-08T19:00").plus(Duration.ofDays(week * 7L));
            expect("OT_LIMIT", () -> rules.plan(actor("b1"), extra, extra.plusSeconds(60)));
        }
        Instant extra = sh("2025-08-25T19:00");
        expect("OT_LIMIT", () -> rules.plan(actor("a1"), extra, extra.plusSeconds(60)));
        rules.release(last);
        assertTrue(rules.plan(actor("a1"), extra, extra.plusSeconds(60)).flags().contains("MONTH_NEAR_LIMIT"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentSeatsCannotBothReserveTheLastDailyCapacity() throws Exception {
        Instant start = sh("2025-09-04T19:00");
        List<Actor> workers = List.of(actor("a1"), actor("b1"));
        List<String> ids = new ArrayList<>();
        List<OvertimeRules.Plan> plans = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Instant from = start.plusSeconds(7200L * i);
            Instant to = from.plusSeconds(7200);
            var plan = rules.plan(workers.get(i), from, to);
            plans.add(plan);
            ids.add(request(workers.get(i), from, to, null, plan));
        }
        var tx = new TransactionTemplate(transactions);
        var pool = Executors.newFixedThreadPool(2);
        var barrier = new CyclicBarrier(2);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i : List.of(0,1)) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        tx.executeWithoutResult(status -> rules.reserve(ids.get(i), workers.get(i), plans.get(i)));
                        return "OK";
                    } catch (ApiError e) { return e.code(); }
                }));
            }
            var results = new HashSet<String>();
            for (var f : futures) results.add(f.get(15, TimeUnit.SECONDS));
            assertEquals(Set.of("OK", "OT_LIMIT"), results);
        } finally {
            pool.shutdownNow();
            for (String id : ids) {
                if (db.queryForObject("SELECT count(*) FROM ot_occupied WHERE request_id=?", Integer.class, id) > 0)
                    tx.executeWithoutResult(status -> rules.release(id));
            }
        }
    }
}
