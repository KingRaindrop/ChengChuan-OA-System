package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ot-request-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000")
@Transactional
class OvertimeServiceTest {
    @Autowired OvertimeService overtime;
    @Autowired OvertimeLedger ledger;
    @Autowired OvertimeRules rules;
    @Autowired Clock clock;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;

    private Actor actor(String seat) { return directory.require(seat); }
    private ObjectNode json() { return mapper.createObjectNode(); }
    private ObjectNode ref(String id) { return json().put("id", id); }
    private ObjectNode plan() {
        var start = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"))
            .plusDays(9).atTime(19, 0).atOffset(ZoneOffset.ofHours(8));
        return json().put("mode", "PLAN").put("reason", "试点联调")
            .put("start", start.toString()).put("end", start.plusHours(1).toString());
    }
    private ObjectNode batch(String... seats) {
        ObjectNode body = plan().put("mode", "BATCH");
        var selected = body.putArray("seats");
        for (String seat : seats) selected.add(seat);
        return body;
    }
    private ObjectNode emergency(String seat, int daysAgo) {
        var src = ledger.sources(actor(seat)).stream()
            .filter(row -> row.get("id").equals("P0-" + seat + "-" + daysAgo)).findFirst().orElseThrow();
        return json().put("mode", "EMERGENCY").put("reason", "P0 恢复服务").put("sourceId", src.get("id"))
            .put("start", src.get("start")).put("end", src.get("end"));
    }
    private Map<?, ?> command(String seat, String op, ObjectNode body) {
        return (Map<?, ?>) overtime.command(actor(seat), "overtime." + op, body);
    }
    private String submit(String seat, ObjectNode body) {
        return (String) command(seat, "apply", body).get("id");
    }
    private void decide(String seat, String id, String decision) {
        command(seat, "decide", ref(id).put("decision", decision));
    }
    private void review(String id, String decision) {
        command("hr", "review", ref(id).put("decision", decision).put("reason", "复核现场时段"));
    }
    private String approvedP0(int daysAgo) {
        String id = submit("a1", emergency("a1", daysAgo));
        decide("ma", id, "APPROVE");
        decide("dir", id, "APPROVE");
        return id;
    }
    private String stage(String id) {
        return db.queryForObject("SELECT stage FROM ot_request WHERE id=?", String.class, id);
    }
    private List<Task> tasks(String seat) {
        List<Task> result = new ArrayList<>();
        overtime.workspace(actor(seat), result);
        return result;
    }
    private Task task(String seat, String id) {
        return tasks(seat).stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }
    private OvertimeService.RecordView request(String seat, String id) {
        var data = overtime.workspace(actor(seat), new ArrayList<>());
        return ((List<?>) data.get("records")).stream().map(OvertimeService.RecordView.class::cast)
            .filter(row -> row.id().equals(id)).findFirst().orElseThrow();
    }
    private void hidden(String seat, String id) {
        List<Task> tasks = new ArrayList<>();
        var data = overtime.workspace(actor(seat), tasks);
        assertTrue(tasks.stream().noneMatch(t -> t.id().equals(id)));
        assertFalse(data.get("records").toString().contains(id));
    }
    private void denied(String code, Runnable action) {
        assertEquals(code, assertThrows(ApiError.class, action::run).code());
    }

    @Test
    void invalidOvertimeZoneDisablesOnlyTheAffectedSeatApplication() {
        db.update("UPDATE ot_profile SET zone_id='Unknown/Invalid' WHERE id='a1'");
        var affected = overtime.workspace(actor("a1"), new ArrayList<>());
        assertEquals(false, affected.get("canApply"));
        assertEquals(0, affected.get("monthCap"));
        var other = overtime.workspace(actor("b1"), new ArrayList<>());
        assertEquals(true, other.get("canApply"));
        assertEquals("Asia/Shanghai", other.get("zone"));
        denied("OT_POLICY", () -> submit("a1", plan()));
    }

    @Test
    void monthlyUsageCountsAllAssignmentsInTheCurrentSeatsCalendarMonth() {
        db.update("""
            UPDATE ot_profile SET country_code='US',region_code='CA',zone_id='America/Los_Angeles',
                work_system='SHIFT' WHERE id='b1'
            """);
        // Both seats see the same instant. In Shanghai it is March, in Los Angeles it is February.
        Clock boundary = Clock.fixed(Instant.parse("2028-02-29T19:00:00Z"), ZoneOffset.UTC);
        var localRules = new OvertimeRules(db, boundary);
        var local = new OvertimeService(db, directory, boundary, localRules,
            new OvertimeLedger(db, boundary, localRules));
        // A Shanghai March reservation that is still in February in Los Angeles counts in both views.
        local.command(actor("a1"), "overtime.apply", json().put("mode", "PLAN").put("reason", "跨岗")
            .put("start", "2028-03-01T06:00+08:00").put("end", "2028-03-01T07:00+08:00"));
        // The later reservation falls in March in both zones.
        local.command(actor("a1"), "overtime.apply", json().put("mode", "PLAN").put("reason", "跨月")
            .put("start", "2028-03-01T19:00+08:00").put("end", "2028-03-01T20:00+08:00"));
        assertEquals(120, local.workspace(actor("a1"), new ArrayList<>()).get("monthMinutes"));
        assertEquals(60, local.workspace(actor("b1"), new ArrayList<>()).get("monthMinutes"));
    }

    @Test
    void requestIsLocalToSeatAndTheTimeLockIsGlobalToPerson() {
        String id = submit("a1", plan());
        assertTrue(task("a1", id).own());
        assertTrue(task("ma", id).canDecide());
        assertEquals("MANAGER", task("ma", id).progress());
        for (String other : List.of("b1","mb","dir","a2")) hidden(other, id);
        denied("FORBIDDEN", () -> decide("b1", id, "WITHDRAW"));
        denied("FORBIDDEN", () -> decide("a1", id, "APPROVE"));
        denied("FORBIDDEN", () -> decide("dir", id, "APPROVE"));
        denied("OT_OVERLAP", () -> submit("b1", plan()));
        decide("ma", id, "REJECT");
        assertEquals("REJECTED", stage(id));
        assertEquals(0, db.queryForObject("SELECT held_min FROM ot_budget WHERE dept_id='A'", Integer.class));
        String second = submit("b1", plan());
        decide("b1", second, "WITHDRAW");
        assertEquals("WITHDRAWN", stage(second));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ot_occupied WHERE person_id='p1'", Integer.class));
    }

    @Test
    void planCannotBeApprovedRetroactivelyAndVerificationCannotStartEarly() {
        String id = submit("a1", plan());
        Instant start = Instant.parse(request("a1", id).start());
        Clock later = Clock.fixed(start, ZoneOffset.UTC);
        var late = new OvertimeService(db, directory, later, new OvertimeRules(db, later), ledger);
        denied("OT_TIME", () -> late.command(actor("ma"), "overtime.decide", ref(id).put("decision", "APPROVE")));
        decide("ma", id, "APPROVE");
        assertEquals("WAIT_VERIFY", stage(id));
        assertFalse(overtime.automatic(id));
        assertFalse(request("a1", id).canVerify());
        denied("OT_NOT_DUE", () -> command("a1", "verify", ref(id)));
        denied("INVALID_INPUT", () -> command("a1", "verify", ref(id).put("verifiedMinutes", 60)));
    }

    @Test
    void rejectsImplicitTimeZoneStaleP0AndClientControlledIdentity() {
        denied("INVALID_INPUT", () -> submit("a1", plan().put("start","2030-01-01T18:00:00")));
        denied("INVALID_INPUT", () -> submit("a1", plan().put("assignmentId", "b1")));
        denied("INVALID_INPUT", () -> submit("a1", plan().put("sourceId", "P0-a1-1")));
        denied("OT_TIME", () -> submit("a1", emergency("a1", 1)
            .put("start", "2010-01-01T19:00+08:00").put("end", "2010-01-01T21:00+08:00")));
        denied("OT_SOURCE", () -> submit("a1", emergency("b1", 1)));
        denied("OT_SOURCE", () -> submit("a2", emergency("a1", 1)));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ot_request", Integer.class));
    }

    @Test
    void managerInitiatedBatchSplitsIntoIndependentDirectorDecisions() {
        denied("FORBIDDEN", () -> submit("a1", batch("a2")));
        denied("FORBIDDEN", () -> submit("ma", batch("a1","b2")));
        denied("INVALID_INPUT", () -> submit("ma", batch("a1","a1")));
        denied("FORBIDDEN", () -> submit("ma", batch("ma")));
        var result = command("ma", "apply", batch("a1","a2"));
        assertEquals(2, ((List<?>) result.get("ids")).size());
        String a = taskFor("a1"), b = taskFor("a2");
        assertNotEquals(a,b);
        hidden("a1", b);
        assertEquals("DIRECTOR", task("dir", a).progress());
        assertTrue(task("ma", a).canWithdraw());
        assertFalse(task("ma", a).canDecide());
        denied("FORBIDDEN", () -> decide("ma", a, "APPROVE"));
        decide("dir", a, "APPROVE");
        decide("dir", b, "REJECT");
        assertEquals("WAIT_VERIFY", stage(a));
        assertEquals("REJECTED", stage(b));
        assertEquals(60, db.queryForObject("SELECT held_min FROM ot_budget WHERE dept_id='A'", Integer.class));
    }

    private String taskFor(String seat) {
        return tasks(seat).stream().filter(Task::own).findFirst().orElseThrow().id();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failureOnLastBatchMemberRollsBackAllReservationsAndRequests() {
        int limit = db.queryForObject("SELECT limit_min FROM ot_budget WHERE dept_id='A'", Integer.class);
        db.update("UPDATE ot_budget SET limit_min=90 WHERE dept_id='A'");
        try {
            denied("OT_BUDGET", () -> submit("ma", batch("a1","a2")));
            for (String table : List.of("ot_request","ot_occupied","ot_slice","ot_cost")) {
                assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
            }
            assertEquals(0, db.queryForObject("SELECT held_min FROM ot_budget WHERE dept_id='A'", Integer.class));
        } finally {
            db.update("UPDATE ot_budget SET limit_min=? WHERE dept_id='A'", limit);
        }
    }

    @Test
    void managerPlanEscalatesAndReplacementManagersCannotInheritPendingVotes() {
        String id = submit("ma", plan());
        assertTrue(task("dir", id).canDecide());
        denied("FORBIDDEN", () -> decide("ma", id, "APPROVE"));
        decide("dir", id, "APPROVE");
        String worker = submit("a1", plan());
        db.update("UPDATE oa_assignment SET manager_id='mb' WHERE id='a1'");
        hidden("ma", worker);
        hidden("mb", worker);
        denied("OT_ROUTE", () -> decide("ma", worker, "APPROVE"));
        denied("FORBIDDEN", () -> decide("mb", worker, "APPROVE"));
        decide("a1", worker, "WITHDRAW");
        db.update("UPDATE oa_assignment SET manager_id='ma' WHERE id='a1'");
        db.update("UPDATE oa_assignment SET person_id='p1' WHERE id='ma'");
        denied("OT_ROUTE", () -> submit("a1", plan()));
    }

    @Test
    void emergencyRequiresTwoVotesAndASingleReservationForTheWholeIncident() {
        ObjectNode full = emergency("a1", 1);
        Instant start = Instant.parse(full.get("start").asText());
        String id = submit("a1", full.deepCopy().put("end", start.plusSeconds(3600).toString()));
        denied("OT_SOURCE", () -> submit("a1", full.deepCopy().put("start", start.plusSeconds(3600).toString())));
        hidden("dir", id);
        decide("ma", id, "APPROVE");
        assertEquals("PENDING", stage(id));
        assertTrue(task("dir", id).canDecide());
        assertFalse(task("ma", id).canDecide());
        decide("dir", id, "REJECT");
        String corrected = approvedP0(1);
        assertTrue(overtime.due(10).contains(corrected));
        assertTrue(overtime.automatic(corrected));
        assertFalse(overtime.automatic(corrected));
        assertEquals("READY", stage(corrected));
        assertEquals(180, request("a1", corrected).verifiedMinutes());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ot_check_history WHERE request_id=?",
            Integer.class, corrected));
        denied("OT_SOURCE", () -> submit("a1", full));
        denied("FORBIDDEN", () -> command("b1", "settle", ref(corrected).put("destination","PAY")));
    }

    @Test
    void timelyEmergencyCanBeApprovedAfterTheSubmissionWindow() {
        String id = submit("a1", emergency("a1", 1));
        Clock later = Clock.offset(clock, Duration.ofDays(5));
        var lateRules = new OvertimeRules(db, later);
        var late = new OvertimeService(db, directory, later, lateRules, new OvertimeLedger(db, later, lateRules));
        for (String seat : List.of("ma", "dir")) {
            late.command(actor(seat), "overtime.decide", ref(id).put("decision", "APPROVE"));
        }
        assertEquals("WAIT_VERIFY", stage(id));
    }

    @Test
    void emergencyRechecksP0StatusParticipationAndReservationBeforeEachVote() {
        String id = submit("a1", emergency("a1", 1));
        db.update("UPDATE collab_incident SET p0=FALSE WHERE id='P0-a1-1'");
        denied("OT_SOURCE", () -> decide("ma", id, "APPROVE"));
        db.update("UPDATE collab_incident SET p0=TRUE WHERE id='P0-a1-1'");
        decide("ma", id, "APPROVE");
        db.update("UPDATE ot_response SET assignment_id='b1' WHERE incident_id='P0-a1-1'");
        denied("OT_SOURCE", () -> decide("dir", id, "APPROVE"));
        db.update("UPDATE ot_response SET assignment_id='a1' WHERE incident_id='P0-a1-1'");
        db.update("DELETE FROM ot_source_hold WHERE request_id=?", id);
        denied("OT_SOURCE", () -> decide("dir", id, "APPROVE"));
        assertEquals("PENDING", stage(id));
    }

    @Test
    void zeroEvidenceRequiresIndependentReviewEvenAfterPunchCorrection() {
        String id = approvedP0(1);
        db.update("DELETE FROM ot_site_evidence WHERE source_id='P0-a1-1'");
        command("a1", "verify", ref(id));
        assertEquals("REVIEW", stage(id));
        assertEquals(0, request("a1", id).verifiedMinutes());
        assertTrue(request("a1", id).canVerify());
        denied("OT_EVIDENCE", () -> review(id, "ACCEPT"));
        db.update("""
            INSERT INTO ot_site_evidence(id,person_id,assignment_id,source_id,start_at,end_at)
            SELECT 'patched',person_id,assignment_id,source_id,start_at,end_at FROM ot_request WHERE id=?
            """, id);
        command("a1", "verify", ref(id));
        assertEquals("REVIEW", stage(id));
        assertFalse(request("a1", id).canVerify());
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM ot_check_history WHERE request_id=?", Integer.class,id));
        review(id, "ACCEPT");
        assertEquals("READY", stage(id));
    }

    @Test
    void voidPreservesActualMinutesAndReleasesTheLiveClaim() {
        String id = approvedP0(2);
        command("a1","verify",ref(id));
        assertEquals("REVIEW", stage(id));
        assertTrue(request("a1", id).flags().contains("PARTIAL_PUNCH"));
        denied("FORBIDDEN", () -> command("dir", "review",
            ref(id).put("decision", "ACCEPT").put("reason", "无复核资格")));
        review(id, "VOID");
        assertEquals("VOID", stage(id));
        assertEquals(90, request("a1", id).verifiedMinutes());
        assertEquals("复核现场时段", db.queryForObject("SELECT review_reason FROM ot_request WHERE id=?",String.class,id));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ot_source_hold WHERE request_id=?",Integer.class,id));
        assertEquals("RELEASED", db.queryForObject("SELECT status FROM ot_cost WHERE request_id=?",String.class,id));
    }

    @Test
    void removingTheReviewerGrantImmediatelyBlocksAnOutstandingReview() {
        String id = approvedP0(2);
        assertTrue(overtime.automatic(id));
        assertTrue(request("hr", id).canReview());
        db.update("DELETE FROM ot_reviewer WHERE assignment_id='hr'");
        assertEquals(List.of(), overtime.workspace(actor("hr"), new ArrayList<>()).get("records"));
        denied("FORBIDDEN", () -> review(id, "ACCEPT"));
        assertEquals("REVIEW", stage(id));
    }
}
