package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class TimeService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;

    public TimeService(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
    }

    private enum Period {
        FULL(480, "09:00–18:00"), AM(180, "09:00–12:00"), PM(300, "13:00–18:00");
        final int minutes;
        final String hours;
        Period(int minutes, String hours) {
            this.minutes = minutes;
            this.hours = hours;
        }
        static Period parse(String code) {
            try {
                return valueOf(code);
            } catch (IllegalArgumentException ex) {
                throw new ApiError(400, "INVALID_INPUT");
            }
        }
        boolean includes(int hour) {
            return this == FULL || (this == AM && hour < 12) || (this == PM && hour >= 13);
        }
    }

    private record Lot(String id, LocalDate validFrom, LocalDate expiresOn, int grantedMinutes,
                       int heldMinutes, int usedMinutes) {
        boolean valid(LocalDate day) {
            return !day.isBefore(validFrom) && (expiresOn == null || !day.isAfter(expiresOn));
        }
        int free() {
            return grantedMinutes - heldMinutes - usedMinutes;
        }
    }
    private record Route(String seat, String dept, String manager, String managerPerson) {}
    private record Sign(Route route, String decision) {}
    private record Review(Leave leave, Sign vote) {}
    private record Leave(String id, String person, String name, LocalDate day, Period period,
                         String status, Instant submitted, String policyCode) {}
    private record Punch(String id, String direction, Instant at) {}
    private record Allocation(String lot, int minutes) {}
    private static final RowMapper<Leave> LEAVE = (rs, n) -> new Leave(
        rs.getString("id"), rs.getString("person_id"), rs.getString("display_name"),
        rs.getObject("leave_day", LocalDate.class), Period.valueOf(rs.getString("segment")),
        rs.getString("status"), rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("policy_code"));
    private static final RowMapper<Sign> SIGN = (rs, n) -> new Sign(
        new Route(rs.getString("employee_seat"), rs.getString("employee_dept"),
            rs.getString("manager_seat"), rs.getString("manager_person")), rs.getString("decision"));
    private static final String SELECT_LEAVE = """
        SELECT r.*, p.display_name FROM time_leave r JOIN oa_person p ON p.id=r.person_id
        """;

    public void seed() {
        Instant now = clock.instant();
        LocalDate day = now.atZone(ZONE).toLocalDate();
        for (String person : directory.active().stream().map(Actor::personId).distinct().toList()) {
            db.update("INSERT INTO time_account(person_id) VALUES (?)", person);
            // The more recent grant expires first, making the FEFO order observable.
            grant(person, day.minusDays(30), day.plusDays(365), 3840);
            grant(person, day.minusDays(10), day.plusDays(30), 720);
        }
        apply(directory.require("a1"), day.plusDays(2), Period.FULL, now.minusSeconds(7 * 60));
        apply(directory.require("a2"), day.plusDays(1), Period.AM, now.minusSeconds(37 * 60));
    }

    private void grant(String person, LocalDate from, LocalDate through, int minutes) {
        db.update("""
            INSERT INTO time_lot(id,person_id,valid_from,expires_on,granted_at,granted_minutes)
            VALUES (?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), person, from, through, from.atStartOfDay(ZONE).toOffsetDateTime(), minutes);
    }

    private Actor current(Actor actor) {
        Actor seat = directory.require(actor.assignmentId());
        if (!seat.personId().equals(actor.personId())) throw new ApiError(403, "FORBIDDEN");
        return seat;
    }

    // The shared command transaction holds this lock until the audit record and outbox commit too.
    private void lock(String person) {
        if (db.queryForList("SELECT person_id FROM time_account WHERE person_id=? FOR UPDATE",
                String.class, person).isEmpty()) throw new ApiError(409, "TIME_ROUTE_CHANGED");
    }

    private List<Lot> lots(String person, boolean forUpdate, String kind) {
        return db.query("""
            SELECT * FROM time_lot WHERE person_id=? AND lot_kind=? ORDER BY expires_on ASC NULLS LAST, granted_at, id
            """ + (forUpdate ? " FOR UPDATE" : ""), (rs, n) -> new Lot(
            rs.getString("id"), rs.getObject("valid_from", LocalDate.class),
            rs.getObject("expires_on", LocalDate.class), rs.getInt("granted_minutes"),
            rs.getInt("held_minutes"), rs.getInt("used_minutes")), person, kind);
    }

    // A missing or non-independent reviewer blocks the whole route, never silently removes one vote.
    private List<Route> route(String person, List<Actor> active) {
        List<Route> result = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(person));
        for (Actor employee : active) {
            if (!employee.personId().equals(person)) continue;
            Actor manager = active.stream().filter(a -> a.assignmentId().equals(employee.managerId()))
                .findFirst().orElse(null);
            if (manager == null || !Set.of("MANAGER", "DIRECTOR").contains(manager.role())
                || !seen.add(manager.personId())) return List.of();
            result.add(new Route(employee.assignmentId(), employee.deptId(), manager.assignmentId(), manager.personId()));
        }
        return result;
    }

    private List<Sign> signs(String id) {
        return db.query("SELECT * FROM time_sign WHERE leave_id=?", SIGN, id);
    }

    private boolean sameRoute(List<Sign> signs, List<Route> current) {
        return !current.isEmpty() && signs.size() == current.size() &&
            signs.stream().allMatch(sign -> current.contains(sign.route()));
    }

    private Sign assigned(List<Sign> signs, Actor actor) {
        return signs.stream().filter(s -> s.route().manager().equals(actor.assignmentId()) &&
            s.route().managerPerson().equals(actor.personId())).findFirst().orElse(null);
    }

    public Object command(Actor actor, String action, JsonNode body) {
        Actor seat = current(actor);
        Set<String> fields = switch (action) {
            case "time.punch" -> Set.of("direction");
            case "time.apply" -> body.has("kind") ? Set.of("date", "period", "kind") : Set.of("date", "period");
            case "time.decide" -> Set.of("id", "decision");
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        };
        if (!body.isObject() || body.size() != fields.size() || !fields.stream().allMatch(body::has))
            throw new ApiError(400, "INVALID_INPUT");
        return switch (action) {
            case "time.punch" -> punch(seat, Inputs.text(body, "direction", 3));
            case "time.apply" -> {
                LocalDate day;
                try {
                    day = LocalDate.parse(Inputs.text(body, "date", 10));
                } catch (DateTimeParseException ex) {
                    throw new ApiError(400, "INVALID_INPUT");
                }
                if (body.has("kind") && !"COMP".equals(Inputs.text(body,"kind",8))) throw new ApiError(400,"INVALID_INPUT");
                yield apply(seat, day, Period.parse(Inputs.text(body, "period", 4)), clock.instant(),
                    body.has("kind") ? "COMP" : "ANNUAL");
            }
            case "time.decide" -> decide(seat, Inputs.text(body, "id", 64), Inputs.text(body, "decision", 8));
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        };
    }

    private List<Punch> punches(String person, LocalDate day) {
        return db.query("""
            SELECT id,direction,punched_at FROM time_punch
            WHERE person_id=? AND shift_day=? AND shift_code='STD'
            """, (rs, n) -> new Punch(rs.getString(1), rs.getString(2),
            rs.getObject(3, OffsetDateTime.class).toInstant()), person, day);
    }

    private boolean onLeave(String person, ZonedDateTime now) {
        List<String> segments = db.queryForList("""
            SELECT segment FROM time_leave WHERE person_id=? AND leave_day=? AND status='APPROVED'
            """, String.class, person, now.toLocalDate());
        return segments.size() == 2 || segments.stream().anyMatch(s -> Period.valueOf(s).includes(now.getHour()));
    }

    private Object punch(Actor actor, String direction) {
        if (!Set.of("IN", "OUT").contains(direction)) throw new ApiError(400, "INVALID_INPUT");
        String person = actor.personId();
        lock(person);
        current(actor);
        ZonedDateTime now = clock.instant().atZone(ZONE);
        List<Punch> existing = punches(person, now.toLocalDate());
        for (Punch p : existing) {
            if (p.direction().equals(direction)) return Map.of("id", p.id());
        }
        if (onLeave(person, now)) throw new ApiError(409, "TIME_ON_LEAVE");
        if ("OUT".equals(direction) && existing.isEmpty()) throw new ApiError(409, "TIME_NEED_IN");
        String id = "PC-" + UUID.randomUUID();
        db.update("""
            INSERT INTO time_punch(id,person_id,shift_day,shift_code,direction,assignment_id,punched_at)
            VALUES (?,?,?,'STD',?,?,?)
            """, id, person, now.toLocalDate(), direction, actor.assignmentId(), now.toOffsetDateTime());
        return Map.of("id", id);
    }

    private void checkPunches(String person, LocalDate day, Period period) {
        List<Punch> existing = punches(person, day);
        if (existing.isEmpty()) return;
        if (existing.stream().anyMatch(p -> period.includes(p.at().atZone(ZONE).getHour())))
            throw new ApiError(409, "TIME_HAS_PUNCH");
        // onLeave treats two approved halves as FULL, including the lunch interval.
        // Check that combined result while the person's account is locked, even at the last vote.
        if (db.queryForObject("""
            SELECT COUNT(*) FROM time_leave
            WHERE person_id=? AND leave_day=? AND status='APPROVED' AND segment<>?
            """, Integer.class, person, day, period.name()) > 0)
            throw new ApiError(409, "TIME_HAS_PUNCH");
    }

    private Object apply(Actor actor, LocalDate day, Period period, Instant submitted) {
        return apply(actor,day,period,submitted,"ANNUAL");
    }

    // Match the same half-open working intervals as overtime, under the shared time_account lock.
    private void checkOvertime(String person,LocalDate day,Period segment) {
        for (var part : List.of(Period.AM,Period.PM)) {
            if (segment!=Period.FULL && segment!=part) continue;
            var start=day.atTime(part==Period.AM ? 9:13,0).atZone(ZONE).toInstant();
            var end=day.atTime(part==Period.AM ? 12:18,0).atZone(ZONE).toInstant();
            if (db.queryForObject("""
                SELECT COUNT(*) FROM ot_occupied WHERE person_id=? AND start_at<? AND end_at>?
                """,Integer.class,person,end,start)>0) throw new ApiError(409,"TIME_OVERLAP");
        }
    }

    private Object apply(Actor actor, LocalDate day, Period period, Instant submitted, String kind) {
        String person = actor.personId();
        lock(person);
        current(actor);
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        if (day.isBefore(today) || day.isAfter(today.plusDays(365))) throw new ApiError(400, "INVALID_INPUT");
        List<Route> reviewers = route(person, directory.active());
        if (reviewers.isEmpty()) throw new ApiError(409, "TIME_ROUTE_CHANGED");
        if (!db.queryForList("""
            SELECT id FROM time_leave WHERE person_id=? AND leave_day=? AND status IN ('PENDING','APPROVED')
              AND (segment='FULL' OR ?='FULL' OR segment=?)
            """, String.class, person, day, period.name(), period.name()).isEmpty())
            throw new ApiError(409, "TIME_OVERLAP");
        checkPunches(person, day, period);
        checkOvertime(person,day,period);

        int remaining = period.minutes;
        List<Allocation> allocations = new ArrayList<>();
        for (Lot lot : lots(person, true, kind)) {
            if (!lot.valid(day) || lot.free() == 0) continue;
            int take = Math.min(lot.free(), remaining);
            allocations.add(new Allocation(lot.id(), take));
            remaining -= take;
            if (remaining == 0) break;
        }
        if (remaining > 0) throw new ApiError(409, "TIME_INSUFFICIENT");

        String id = "LV-" + UUID.randomUUID();
        db.update("""
            INSERT INTO time_leave(id,person_id,assignment_id,leave_day,segment,requested_minutes,
                                   policy_code,status,created_at) VALUES (?,?,?,?,?,?,?,'PENDING',?)
            """, id, person, actor.assignmentId(), day, period.name(), period.minutes,
            "COMP".equals(kind) ? "FEFO-COMP-1" : "FEFO-STD-1", submitted.atOffset(ZoneOffset.UTC));
        for (Allocation allocation : allocations) {
            if (db.update("""
                UPDATE time_lot SET held_minutes=held_minutes+?
                WHERE id=? AND person_id=? AND granted_minutes-held_minutes-used_minutes>=?
                """, allocation.minutes(), allocation.lot(), person, allocation.minutes()) != 1)
                throw new ApiError(409, "TIME_INSUFFICIENT");
            db.update("INSERT INTO time_allocation(leave_id,lot_id,minutes) VALUES (?,?,?)",
                id, allocation.lot(), allocation.minutes());
        }
        for (Route reviewer : reviewers) {
            db.update("""
                INSERT INTO time_sign(leave_id,employee_seat,employee_dept,manager_seat,manager_person)
                VALUES (?,?,?,?,?)
                """, id, reviewer.seat(), reviewer.dept(), reviewer.manager(), reviewer.managerPerson());
        }
        return Map.of("id", id);
    }

    private Object decide(Actor actor, String id, String decision) {
        if (!Set.of("APPROVE", "REJECT", "WITHDRAW").contains(decision)) throw new ApiError(400, "INVALID_INPUT");
        List<String> owners = db.queryForList("""
            SELECT person_id FROM time_leave WHERE id=? AND (person_id=? OR EXISTS (
              SELECT 1 FROM time_sign WHERE leave_id=? AND manager_seat=? AND manager_person=?))
            """, String.class, id, actor.personId(), id, actor.assignmentId(), actor.personId());
        if (owners.isEmpty()) throw new ApiError(403, "FORBIDDEN");
        String person = owners.get(0);
        lock(person);
        current(actor);
        Leave leave = db.queryForObject(SELECT_LEAVE + " WHERE r.id=?", LEAVE, id);
        boolean withdraw = "WITHDRAW".equals(decision);
        if (withdraw != actor.personId().equals(person)) throw new ApiError(403, "FORBIDDEN");
        if (leave == null || !"PENDING".equals(leave.status())) throw new ApiError(409, "TIME_CLOSED");
        OffsetDateTime when = clock.instant().atOffset(ZoneOffset.UTC);
        if (!withdraw) {
            List<Sign> votes = signs(id);
            Sign own = assigned(votes, actor);
            if (own == null) throw new ApiError(403, "FORBIDDEN");
            if (!sameRoute(votes, route(person, directory.active()))) throw new ApiError(409, "TIME_ROUTE_CHANGED");
            if (!"PENDING".equals(own.decision())) throw new ApiError(409, "TIME_CLOSED");
            if ("APPROVE".equals(decision)) {
                if (leave.day().isBefore(when.atZoneSameInstant(ZONE).toLocalDate()))
                    throw new ApiError(409, "TIME_CLOSED");
                checkPunches(person, leave.day(), leave.period());
                checkOvertime(person,leave.day(),leave.period());
            }
            if (db.update("""
                UPDATE time_sign SET decision=?,decided_at=? WHERE leave_id=? AND manager_seat=? AND decision='PENDING'
                """, decision, when, id, actor.assignmentId()) != 1) throw new ApiError(409, "TIME_CLOSED");
            if ("APPROVE".equals(decision) && votes.stream().filter(s -> "PENDING".equals(s.decision())).count() > 1)
                return Map.of("id", id);
        }
        String status = withdraw ? "WITHDRAWN" : "APPROVE".equals(decision) ? "APPROVED" : "REJECTED";
        if (db.update("""
            UPDATE time_leave SET status=?,closed_at=?,closed_by=? WHERE id=? AND status='PENDING'
            """, status, when, actor.assignmentId(), id) != 1) throw new ApiError(409, "TIME_CLOSED");
        db.update("UPDATE time_sign SET decision='VOID',decided_at=? WHERE leave_id=? AND decision='PENDING'", when, id);
        List<Allocation> allocations = db.query("SELECT lot_id,minutes FROM time_allocation WHERE leave_id=?",
            (rs, n) -> new Allocation(rs.getString(1), rs.getInt(2)), id);
        if (allocations.stream().mapToInt(Allocation::minutes).sum() != leave.period().minutes)
            throw new IllegalStateException("Incomplete leave allocation");
        for (Allocation a : allocations) {
            int used = "APPROVED".equals(status) ? a.minutes() : 0;
            if (db.update("""
                UPDATE time_lot SET held_minutes=held_minutes-?,used_minutes=used_minutes+?
                WHERE id=? AND person_id=? AND held_minutes>=?
                """, a.minutes(), used, a.lot(), person, a.minutes()) != 1)
                throw new IllegalStateException("Missing leave hold");
        }
        return Map.of("id", id);
    }

    public List<Task> tasks(Actor actor) {
        Actor viewer = current(actor);
        List<Actor> active = directory.active();
        Map<Leave, List<Sign>> visible = db.query("""
            SELECT r.*, p.display_name, v.employee_seat, v.employee_dept, v.manager_seat,
                   v.manager_person, v.decision
            FROM time_leave r JOIN oa_person p ON p.id=r.person_id JOIN time_sign v ON v.leave_id=r.id
            WHERE r.person_id=? OR EXISTS (
              SELECT 1 FROM time_sign s WHERE s.leave_id=r.id AND s.manager_seat=? AND s.manager_person=?)
            ORDER BY r.created_at DESC,r.id
            """, (rs, n) -> new Review(LEAVE.mapRow(rs, n), SIGN.mapRow(rs, n)),
            viewer.personId(), viewer.assignmentId(), viewer.personId()).stream()
            .collect(Collectors.groupingBy(Review::leave, LinkedHashMap::new,
                Collectors.mapping(Review::vote, Collectors.toList())));
        List<Task> result = new ArrayList<>();
        for (var entry : visible.entrySet()) {
            Leave leave = entry.getKey();
            boolean owner = viewer.personId().equals(leave.person());
            List<Sign> votes = entry.getValue();
            Sign myVote = assigned(votes, viewer);
            if (!owner && (myVote == null || !sameRoute(votes, route(leave.person(), active)))) continue;
            boolean pending = "PENDING".equals(leave.status());
            long approved = votes.stream().filter(s -> "APPROVE".equals(s.decision())).count();
            String department = owner ? viewer.deptName() : active.stream()
                .filter(a -> a.assignmentId().equals(myVote.route().seat())).findFirst().orElseThrow().deptName();
            String summary = leave.day() + " · " + leave.period().hours + " · " + leave.period().minutes + " min";
            result.add(new Task(leave.id(), "LEAVE", "FEFO-COMP-1".equals(leave.policyCode()) ? "调休申请" : "请假申请", leave.name(), department, summary,
                leave.submitted().toString(), leave.status(), pending && !owner && "PENDING".equals(myVote.decision()),
                pending && owner, approved + "/" + votes.size(), owner));
        }
        return result;
    }

    private Map<String, Object> today(String person, ZonedDateTime now) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("inAt", null);
        result.put("outAt", null);
        for (Punch p : punches(person, now.toLocalDate())) {
            result.put(p.direction().equals("IN") ? "inAt" : "outAt", p.at().toString());
        }
        String status = onLeave(person, now) ? "LEAVE" : result.get("outAt") != null ? "DONE"
            : result.get("inAt") != null ? "ON" : "OFF";
        result.put("status", status);
        return result;
    }

    private String presence(String status, int hour) {
        if ("LEAVE".equals(status) || "DONE".equals(status)) return status;
        if (hour < 9) return "BEFORE";
        if (hour == 12) return "BREAK";
        if (hour >= 18) return "AFTER";
        return status;
    }

    public Map<String, Object> view(Actor actor) {
        Actor viewer = current(actor);
        ZonedDateTime now = clock.instant().atZone(ZONE);
        LocalDate day = now.toLocalDate();
        List<Lot> lots = lots(viewer.personId(), false, "ANNUAL");
        List<Lot> comp = lots(viewer.personId(),false,"COMP");
        Map<String, Object> today = today(viewer.personId(), now);
        List<Actor> active = directory.active();
        List<Map<String, String>> team = active.stream()
            .filter(a -> viewer.assignmentId().equals(a.managerId()))
            .filter(a -> Set.of("MANAGER", "DIRECTOR").contains(viewer.role()))
            .map(a -> Map.of("assignmentId", a.assignmentId(), "name", a.name(), "presence",
                presence((String) today(a.personId(), now).get("status"), now.getHour()))).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("businessDate", day.toString());
        result.put("maxDate", day.plusDays(365).toString());
        result.put("asOf", now.toInstant().toString());
        result.put("today", today);
        result.put("presence", presence((String) today.get("status"), now.getHour()));
        result.put("team", team);
        result.put("approverCount", route(viewer.personId(), active).size());
        result.put("availableMinutes", lots.stream().filter(l -> l.valid(day)).mapToInt(Lot::free).sum());
        result.put("heldMinutes", lots.stream().mapToInt(Lot::heldMinutes).sum());
        result.put("usedMinutes", lots.stream().mapToInt(Lot::usedMinutes).sum());
        result.put("compMinutes", comp.stream().filter(l -> l.valid(day)).mapToInt(Lot::free).sum());
        result.put("compHeldMinutes", comp.stream().mapToInt(Lot::heldMinutes).sum());
        result.put("compUsedMinutes", comp.stream().mapToInt(Lot::usedMinutes).sum());
        result.put("lots", lots);
        return result;
    }
}
