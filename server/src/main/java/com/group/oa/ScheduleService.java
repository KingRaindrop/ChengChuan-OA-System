package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ScheduleService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> ADD_FIELDS = Set.of("date", "start", "end", "title", "place");
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;

    public ScheduleService(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
    }

    public record Item(String id, String date, String start, String end,
                       String title, String place, String source) {}

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    private Actor current(Actor actor) {
        Actor seat = directory.require(actor.assignmentId());
        if (!seat.personId().equals(actor.personId()) || !seat.empNo().equals(actor.empNo())
                || !seat.deptId().equals(actor.deptId())) throw new ApiError(403, "FORBIDDEN");
        return seat;
    }

    public void seed() {
        LocalDate date = today();
        for (Actor seat : directory.active()) {
            switch (seat.assignmentId()) {
                case "ma" -> {
                    insert(seat, date, "09:30", "10:00", "设计周会", "3A 会议室");
                    insert(seat, date, "13:30", "14:30", "产品体验评审", "5B 会议室");
                    insert(seat, date, "16:00", "16:30", "预算核对", "3A 会议室");
                }
                case "a1", "a2" -> insert(seat, date, "09:30", "10:00", "设计周会", "3A 会议室");
                case "b1", "b2", "mb" -> insert(seat, date, "10:00", "10:30", "版本发布排期", "6C 会议室");
                default -> insert(seat, date, "14:00", "14:45", "分部运营例会", "2A 会议室");
            }
        }
    }

    public Map<String, Object> view(Actor actor) {
        Actor seat = current(actor);
        LocalDate today = today();
        LocalDate from = today.minusYears(1);
        LocalDate through = today.plusYears(1);
        List<Item> items = new ArrayList<>(db.query("""
            SELECT id,event_day,starts_at,ends_at,title,place FROM schedule_item
            WHERE person_id=? AND assignment_id=? AND dept_id=? AND event_day BETWEEN ? AND ?
            """, (rs, n) -> new Item(rs.getString("id"), rs.getObject("event_day", LocalDate.class).toString(),
            rs.getObject("starts_at", LocalTime.class).toString(), rs.getObject("ends_at", LocalTime.class).toString(),
            rs.getString("title"), rs.getString("place"), "PERSONAL"),
            seat.personId(), seat.assignmentId(), seat.deptId(), from, through));
        // Only the shared, approved absence interval crosses the person's assignment boundary.
        items.addAll(db.query("""
            SELECT id,leave_day,segment FROM time_leave
            WHERE person_id=? AND status='APPROVED' AND leave_day BETWEEN ? AND ?
            """, (rs, n) -> {
                String segment = rs.getString("segment");
                return new Item(rs.getString("id"), rs.getObject("leave_day", LocalDate.class).toString(),
                    "PM".equals(segment) ? "13:00" : "09:00", "AM".equals(segment) ? "12:00" : "18:00",
                    "已批准休假", "", "LEAVE");
            }, seat.personId(), from, through));
        items.sort(Comparator.comparing(Item::date).thenComparing(Item::start)
            .thenComparing(Item::end).thenComparing(Item::id));
        return Map.of("items", items);
    }

    public Object command(Actor actor, String action, JsonNode body) {
        Actor seat = current(actor);
        if (!body.isObject()) throw invalid();
        if ("calendar.delete".equals(action)) {
            if (body.size() != 1) throw invalid();
            String id = Inputs.text(body, "id", 64);
            int count = db.update("""
                DELETE FROM schedule_item WHERE id=? AND person_id=? AND assignment_id=? AND dept_id=?
                """, id, seat.personId(), seat.assignmentId(), seat.deptId());
            if (count != 1) throw new ApiError(403, "FORBIDDEN");
            return Map.of("id", id);
        }
        if (!"calendar.add".equals(action)) throw invalid();
        body.fieldNames().forEachRemaining(field -> {
            if (!ADD_FIELDS.contains(field)) throw invalid();
        });
        LocalDate day;
        try {
            day = LocalDate.parse(Inputs.text(body, "date", 10));
        } catch (DateTimeParseException ex) {
            throw invalid();
        }
        LocalDate now = today();
        if (day.isBefore(now.minusYears(1)) || day.isAfter(now.plusYears(1))) throw invalid();
        String start = hourMinute(body, "start");
        String end = hourMinute(body, "end");
        if (start.compareTo(end) >= 0) throw invalid();
        String title = Inputs.text(body, "title", 80);
        JsonNode placeField = body.path("place");
        if (body.hasNonNull("place") && !placeField.isTextual()) throw invalid();
        String place = placeField.asText("").strip();
        if (place.length() > 80 || place.chars().anyMatch(Character::isISOControl)
            || title.chars().anyMatch(Character::isISOControl)) throw invalid();
        return Map.of("id", insert(seat, day, start, end, title, place));
    }

    private static ApiError invalid() {
        return new ApiError(400, "INVALID_INPUT");
    }

    private static String hourMinute(JsonNode body, String field) {
        String time = Inputs.text(body, field, 5);
        if (!time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) throw invalid();
        return time;
    }

    private String insert(Actor seat, LocalDate day, String start, String end, String title, String place) {
        String id = "CAL-" + UUID.randomUUID();
        db.update("""
            INSERT INTO schedule_item(id,person_id,assignment_id,dept_id,event_day,starts_at,ends_at,title,place)
            VALUES (?,?,?,?,?,?,?,?,?)
            """, id, seat.personId(), seat.assignmentId(), seat.deptId(), day,
            LocalTime.parse(start), LocalTime.parse(end), title, place);
        return id;
    }
}
