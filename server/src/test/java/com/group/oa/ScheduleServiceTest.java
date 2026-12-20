package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ScheduleServiceTest {
    @Autowired ScheduleService schedule;
    @Autowired TimeService time;
    @Autowired Directory directory;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Clock clock;

    private LocalDate day() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    }

    @SuppressWarnings("unchecked")
    private List<ScheduleService.Item> items(String seat) {
        return (List<ScheduleService.Item>) schedule.view(directory.require(seat)).get("items");
    }

    private String command(String seat, String action, Map<String, ?> body) {
        Object result = schedule.command(directory.require(seat), "calendar." + action, json.valueToTree(body));
        return ((Map<?, ?>) result).get("id").toString();
    }

    @Test
    void seededSlotsAndPersonalRemindersAreOrderedAndAllowOverlap() {
        for (Actor seat : directory.active()) assertFalse(items(seat.assignmentId()).isEmpty());
        assertEquals(List.of("09:30", "13:30", "16:00"), items("ma").stream()
            .filter(i -> i.source().equals("PERSONAL") && i.date().equals(day().toString()))
            .map(ScheduleService.Item::start).toList());
        String first = command("ma", "add", Map.of("date", day().minusDays(1).toString(),
            "start", "09:45", "end", "10:45", "title", "昨日回顾"));
        String second = command("ma", "add", Map.of("date", day().toString(),
            "start", "09:45", "end", "10:45", "title", "个人提醒", "place", "  "));
        var calendar = items("ma");
        assertEquals(first, calendar.get(0).id());
        assertEquals(second, calendar.get(2).id());
        assertEquals("", calendar.get(2).place());
        assertEquals(second, command("ma", "delete", Map.of("id", second)));
        assertTrue(items("ma").stream().noneMatch(i -> i.id().equals(second)));
    }

    @Test
    void personalItemsCannotBeReadOrRemovedByAnotherSeatOrManager() {
        var seat = directory.require("a1");
        String id = command("a1", "add", Map.of("date", day().toString(),
            "start", "11:00", "end", "11:30", "title", "独立事项", "place", "4C"));
        for (String other : List.of("b1", "ma", "a2")) {
            assertTrue(items(other).stream().noneMatch(i -> i.id().equals(id)));
            var denied = assertThrows(ApiError.class, () -> command(other, "delete", Map.of("id", id)));
            assertEquals("FORBIDDEN", denied.code());
        }
        assertTrue(items("a1").stream().anyMatch(i -> i.id().equals(id)));
        db.update("UPDATE oa_assignment SET active=FALSE WHERE id='a1'");
        assertEquals("FORBIDDEN", assertThrows(ApiError.class, () -> schedule.view(seat)).code());
        assertThrows(ApiError.class, () -> schedule.command(seat, "calendar.delete",
            json.valueToTree(Map.of("id", id))));
    }

    @Test
    void onlyFinalApprovalProjectsSharedReadOnlyLeave() {
        var day = day().plusDays(6).toString();
        var result = time.command(directory.require("a1"), "time.apply",
            json.valueToTree(Map.of("date", day, "period", "PM")));
        var id = ((Map<?, ?>) result).get("id").toString();
        var approve = json.valueToTree(Map.of("id", id, "decision", "APPROVE"));
        time.command(directory.require("ma"), "time.decide", approve);
        assertTrue(items("b1").stream().noneMatch(i -> i.id().equals(id)));
        time.command(directory.require("mb"), "time.decide", approve);
        for (String seat : List.of("a1", "b1")) {
            var item = items(seat).stream().filter(i -> i.id().equals(id)).findFirst().orElseThrow();
            assertEquals(new ScheduleService.Item(id, day, "13:00", "18:00", "已批准休假", "", "LEAVE"), item);
            var denied = assertThrows(ApiError.class, () -> command(seat, "delete", Map.of("id", id)));
            assertEquals("FORBIDDEN", denied.code());
        }
        assertTrue(items("ma").stream().noneMatch(i -> i.id().equals(id)));
        assertEquals("APPROVED", db.queryForObject("SELECT status FROM time_leave WHERE id=?", String.class, id));
    }

    @Test
    void rejectsOutOfWindowDatesInvalidTimesAndForgedFields() {
        var date = day().toString();
        for (var body : List.of(
            Map.of("date", "2026-02-30", "start", "09:00", "end", "11:00", "title", "测试"),
            Map.of("date", day().plusYears(1).plusDays(1).toString(), "start", "09:00", "end", "10:00", "title", "测试"),
            Map.of("date", date, "start", "09:60", "end", "10:05", "title", "测试"),
            Map.of("date", date, "start", "08:30", "end", "24:00", "title", "测试"),
            Map.of("date", date, "start", "08:30", "end", "08:30", "title", "测试"),
            Map.of("date", date, "start", "10:30", "end", "08:30", "title", "测试"),
            Map.of("date", date, "start", "10:30", "end", "11:30", "title", "  "),
            Map.of("date", date, "start", "10:30", "end", "11:30", "title", "测试", "assignmentId", "b1"))) {
            var invalid = assertThrows(ApiError.class, () -> command("a1", "add", body));
            assertEquals("INVALID_INPUT", invalid.code());
        }
    }

    @Test
    void shanghaiDateWindowIsInclusiveAndIndependentOfClockZone() {
        var utc = Clock.fixed(Instant.parse("2027-01-01T16:01:00Z"), ZoneOffset.UTC);
        var fixed = new ScheduleService(db, directory, utc);
        var seat = directory.require("ma");
        for (String date : List.of("2026-01-02", "2028-01-02")) {
            fixed.command(seat, "calendar.add", json.valueToTree(Map.of(
                "date", date, "start", "00:00", "end", "00:30", "title", "边界日期")));
        }
        assertThrows(ApiError.class, () -> fixed.command(seat, "calendar.add", json.valueToTree(
            Map.of("date", "2026-01-01", "start", "00:00", "end", "00:30", "title", "范围外"))));
        var calendar = json.valueToTree(fixed.view(seat)).path("items");
        assertEquals("2026-01-02", calendar.get(0).path("date").asText());
        assertEquals("2028-01-02", calendar.get(calendar.size() - 1).path("date").asText());
    }
}
