package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:time_cases;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class TimeServiceTest {
    @Autowired TimeService service;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;

    private JsonNode view(String seat) {
        return json.valueToTree(service.view(directory.require(seat)));
    }

    private String act(String seat, String action, Map<String, String> body) {
        Object result = service.command(directory.require(seat), "time." + action, json.valueToTree(body));
        return ((Map<?, ?>) result).get("id").toString();
    }

    private LocalDate today() {
        return LocalDate.parse(view("a1").path("businessDate").asText());
    }

    private String submit(String seat, LocalDate date, String period) {
        return act(seat, "apply", Map.of("date", date.toString(), "period", period));
    }

    private void vote(String seat, String id, String decision) {
        act(seat, "decide", Map.of("id", id, "decision", decision));
    }

    private Optional<Task> task(String seat, String id) {
        return service.tasks(directory.require(seat)).stream().filter(t -> t.id().equals(id)).findFirst();
    }

    private void expect(String code, Executable action) {
        assertEquals(code, assertThrows(ApiError.class, action).code());
    }

    @Test
    void twoSeededApplicationsAreRealAndOnlyVisibleToParticipants() {
        var pending = service.tasks(directory.require("ma")).stream().filter(Task::canDecide).toList();
        assertEquals(2, pending.size());
        String shared = pending.stream().filter(t -> t.progress().equals("0/2")).findFirst().orElseThrow().id();
        String single = pending.stream().filter(t -> t.progress().equals("0/1")).findFirst().orElseThrow().id();
        assertTrue(task("mb", single).isEmpty());
        assertTrue(task("dir", shared).isEmpty());
        assertTrue(task("a2", shared).isEmpty());
        assertEquals(directory.require("b1").deptName(), task("mb", shared).orElseThrow().deptName());
        expect("FORBIDDEN", () -> vote("mb", single, "APPROVE"));
        expect("FORBIDDEN", () -> vote("ma", shared, "WITHDRAW"));
        expect("FORBIDDEN", () -> vote("a1", shared, "APPROVE"));
        vote("ma", single, "APPROVE");
        assertEquals("APPROVED", task("a2", single).orElseThrow().status());
        assertEquals(180, view("a2").path("usedMinutes").asInt());
    }

    @Test
    void bothSeatsAndManagersSeeOneHoldAndOneFinalCharge() {
        LocalDate day = today();
        int initial = view("a1").path("availableMinutes").asInt();
        int alreadyHeld = view("a1").path("heldMinutes").asInt();
        String id = submit("b1", day, "FULL");
        assertEquals(initial - 480, view("a1").path("availableMinutes").asInt());
        assertEquals(alreadyHeld + 480, view("b1").path("heldMinutes").asInt());
        expect("TIME_OVERLAP", () -> submit("a1", day, "AM"));
        vote("ma", id, "APPROVE");
        assertFalse(task("ma", id).orElseThrow().canDecide());
        assertTrue(task("mb", id).orElseThrow().canDecide());
        assertEquals("1/2", task("a1", id).orElseThrow().progress());
        expect("TIME_CLOSED", () -> vote("ma", id, "APPROVE"));
        assertEquals(0, view("a1").path("usedMinutes").asInt());
        vote("mb", id, "APPROVE");
        for (String seat : List.of("a1", "b1")) {
            assertEquals(480, view(seat).path("usedMinutes").asInt());
            assertEquals(alreadyHeld, view(seat).path("heldMinutes").asInt());
            assertEquals("LEAVE", view(seat).at("/today/status").asText());
            assertEquals("2/2", task(seat, id).orElseThrow().progress());
        }
        for (String manager : List.of("ma", "mb")) {
            var reports = view(manager).path("team");
            assertEquals(2, reports.size());
            assertEquals("LEAVE", reports.get(0).path("presence").asText());
            assertFalse(reports.get(0).has("heldMinutes"));
            assertFalse(reports.get(0).has("inAt"));
        }
        expect("TIME_CLOSED", () -> vote("b1", id, "WITHDRAW"));
        expect("TIME_CLOSED", () -> vote("mb", id, "APPROVE"));
        expect("TIME_ON_LEAVE", () -> act("b1", "punch", Map.of("direction", "IN")));
    }

    @Test
    void fefoSplitsAndReleasesOriginalLotsEvenAfterOneSignature() {
        var original = view("a1").path("lots");
        String id = submit("a1", today().plusDays(5), "FULL");
        var lots = view("b1").path("lots");
        assertEquals(720, lots.get(0).path("heldMinutes").asInt());
        assertEquals(240, lots.get(1).path("heldMinutes").asInt());
        vote("mb", id, "APPROVE");
        vote("ma", id, "REJECT");
        assertEquals("REJECTED", task("b1", id).orElseThrow().status());
        assertEquals(original, view("a1").path("lots"));
        expect("TIME_CLOSED", () -> vote("ma", id, "REJECT"));
        String next = submit("b1", today().plusDays(31), "AM");
        assertEquals(original.get(0), view("b1").at("/lots/0"));
        assertEquals(180, view("b1").at("/lots/1/heldMinutes").asInt());
        vote("ma", next, "APPROVE");
        vote("a1", next, "WITHDRAW");
        assertEquals(original, view("b1").path("lots"));
        assertEquals("WITHDRAWN", task("mb", next).orElseThrow().status());
        expect("TIME_CLOSED", () -> vote("mb", next, "APPROVE"));
    }

    @Test
    void shiftDeduplicationUsesNaturalPersonAndServerDate() {
        expect("TIME_NEED_IN", () -> act("a1", "punch", Map.of("direction", "OUT")));
        var in = Map.of("direction", "IN");
        String id = act("a1", "punch", in);
        assertEquals(id, act("b1", "punch", in));
        assertEquals("ON", view("b1").at("/today/status").asText());
        expect("TIME_HAS_PUNCH", () -> submit("b1", today(), "FULL"));
        String out = act("b1", "punch", Map.of("direction", "OUT"));
        assertEquals(out, act("a1", "punch", Map.of("direction", "OUT")));
        assertEquals("DONE", view("a1").at("/today/status").asText());
        assertEquals(2, db.queryForObject("SELECT count(*) FROM time_punch WHERE person_id='p1'", Integer.class));
    }

    @Test
    void halfDayResetsAtLunchAndPendingRequestCannotErasePunch() {
        LocalDate day = today();
        String am = submit("a1", day, "AM");
        String pm = submit("b1", day, "PM");
        vote("ma", am, "APPROVE");
        vote("mb", am, "APPROVE");
        var zone = ZoneId.of("Asia/Shanghai");
        for (int hour : List.of(10, 12, 14, 19)) {
            var instant = day.atTime(hour, 0).atZone(zone).toInstant();
            var at = new TimeService(db, directory, Clock.fixed(instant, zone));
            String expected = switch (hour) {
                case 10 -> "LEAVE";
                case 12 -> "BREAK";
                case 14 -> "OFF";
                default -> "AFTER";
            };
            assertEquals(expected, at.view(directory.require("b1")).get("presence"));
            if (hour == 14) {
                at.command(directory.require("a1"), "time.punch", json.valueToTree(Map.of("direction", "IN")));
                assertEquals("ON", at.view(directory.require("b1")).get("presence"));
            }
        }
        expect("TIME_HAS_PUNCH", () -> vote("ma", pm, "APPROVE"));
        vote("a1", pm, "WITHDRAW");
    }

    @Test
    void twoHalfDayApprovalsCannotCoverAnExistingMiddayPunchAcrossSeats() {
        LocalDate day = today();
        String am = submit("a1", day, "AM");
        String pm = submit("b1", day, "PM");
        vote("ma", am, "APPROVE");
        vote("mb", am, "APPROVE");
        vote("ma", pm, "APPROVE");
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        var noon = new TimeService(db, directory, Clock.fixed(day.atTime(12, 30).atZone(zone).toInstant(), zone));
        noon.command(directory.require("a1"), "time.punch", json.valueToTree(Map.of("direction", "IN")));
        expect("TIME_HAS_PUNCH", () -> vote("mb", pm, "APPROVE"));
        assertEquals("1/2", task("b1", pm).orElseThrow().progress());
        assertEquals(180, view("a1").path("usedMinutes").asInt());
        vote("b1", pm, "WITHDRAW");
        expect("TIME_HAS_PUNCH", () -> submit("b1", day, "PM"));
        assertEquals("ON", ((Map<?, ?>) noon.view(directory.require("b1")).get("today")).get("status"));
    }

    @Test
    void staleManagerOrLostSecondSeatCannotBypassCountersignature() {
        String id = submit("a1", today().plusDays(7), "AM");
        vote("ma", id, "APPROVE");
        db.update("UPDATE oa_assignment SET manager_id='dir' WHERE id='b1'");
        expect("TIME_ROUTE_CHANGED", () -> vote("mb", id, "APPROVE"));
        assertTrue(task("mb", id).isEmpty());
        assertTrue(task("dir", id).isEmpty());
        db.update("UPDATE oa_assignment SET active=FALSE WHERE id='b1'");
        assertTrue(task("ma", id).isEmpty());
        vote("a1", id, "WITHDRAW");
        assertEquals("WITHDRAWN", task("a1", id).orElseThrow().status());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void independentTransactionsCannotBothSpendTheLastDay() throws Exception {
        // The first lot has expired on these dates. Seven of eight long-lived days are held.
        var tx = new TransactionTemplate(transactions);
        LocalDate base = today().plusDays(60);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            tx.executeWithoutResult(status -> {
                for (int day = 0; day < 7; day++) submit("b2", base.plusDays(day), "FULL");
            });
            List<Future<String>> futures = new ArrayList<>();
            for (int day : List.of(7, 8)) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        return tx.execute(status -> submit("b2", base.plusDays(day), "FULL"));
                    } catch (ApiError error) {
                        return error.code();
                    }
                }));
            }
            List<String> outcomes = new ArrayList<>();
            for (var future : futures) outcomes.add(future.get(15, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(r -> r.startsWith("LV-")).count());
            assertEquals(1, Collections.frequency(outcomes, "TIME_INSUFFICIENT"));
            assertEquals(3840, view("b2").at("/lots/1/heldMinutes").asInt());
        } finally {
            pool.shutdownNow();
            tx.executeWithoutResult(status -> {
                for (String id : db.queryForList("""
                    SELECT id FROM time_leave WHERE person_id='p6' AND status='PENDING' AND leave_day BETWEEN ? AND ?
                    """, String.class, base, base.plusDays(8))) vote("b2", id, "WITHDRAW");
            });
        }
    }
}
