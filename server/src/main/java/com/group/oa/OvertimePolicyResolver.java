package com.group.oa;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

/** Synthetic pilot rules only. Country/region labels are not a statement of legal applicability. */
final class OvertimePolicyResolver {
    record Profile(String id, ZoneId zone, Instant until) {}
    record Caps(int day, int week, int month) {}
    record Policy(String id, String calendar, Caps caps, int work, int rest, int holiday, boolean payOnly,
                  boolean allowed, int minimum) {
        int rate(String kind) {
            return switch (kind) {
                case "WORK" -> work;
                case "REST" -> rest;
                case "HOLIDAY" -> holiday;
                default -> throw missing();
            };
        }
    }
    record Slice(Profile profile, Policy policy, LocalDate day, String kind, Instant from, Instant to) {
        int minutes() { return Math.toIntExact(Duration.between(from, to).toMinutes()); }
    }
    private final JdbcTemplate db;
    OvertimePolicyResolver(JdbcTemplate db) { this.db = db; }

    static ApiError missing() { return new ApiError(409, "OT_POLICY"); }
    private static ApiError shiftConflict() { return new ApiError(409, "OT_SHIFT"); }
    static Instant instant(ResultSet rs, String field) throws SQLException {
        var value = rs.getObject(field, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    void seed() {
        for (String role : List.of("EMPLOYEE", "MANAGER", "DIRECTOR")) {
            String grade = role.equals("EMPLOYEE") ? "P1" : role.equals("MANAGER") ? "M1" : "M2";
            String id = "SH-" + role + "-1";
            db.update("""
                INSERT INTO ot_policy(id,entity_id,branch_id,country_code,region_code,zone_id,job_code,
                    grade_code,work_system,valid_from,calendar_rev,day_cap,week_cap,month_cap,
                    work_rate,rest_rate,holiday_rate,pay_only)
                VALUES (?,'e1','sh','CN','SH','Asia/Shanghai',?,?,'STANDARD',DATE '2000-01-01',
                    'SH-DEMO-1',180,720,2160,1500,2000,3000,FALSE)
                """, id, role, grade);
            db.update("INSERT INTO ot_work_slot VALUES (?,540,720),(?,780,1080)", id, id);
            db.update("""
                INSERT INTO ot_profile(id,assignment_id,person_id,dept_id,role_code,country_code,region_code,
                    zone_id,job_code,grade_code,work_system,effective_at)
                SELECT a.id,a.id,a.person_id,a.dept_id,a.role_code,'CN','SH','Asia/Shanghai',a.role_code,?,
                    'STANDARD',? FROM oa_assignment a JOIN oa_dept d ON d.id=a.dept_id
                WHERE a.role_code=? AND a.active AND d.entity_id='e1' AND d.branch_id='sh'
                """, grade, Instant.parse("2000-01-01T00:00:00Z"), role);
        }
        // An overseas posting can retain its home legal entity and cost branch.
        db.update("""
            INSERT INTO ot_policy(id,entity_id,branch_id,country_code,region_code,zone_id,job_code,
                grade_code,work_system,valid_from,calendar_rev,day_cap,week_cap,month_cap,
                work_rate,rest_rate,holiday_rate,pay_only)
            VALUES ('CA-EMPLOYEE-1','e1','sh','US','CA','America/Los_Angeles','EMPLOYEE','P1','SHIFT',
                DATE '2000-01-01','CA-DEMO-1',240,600,1800,1250,1500,2000,TRUE)
            """);
        db.update("INSERT INTO ot_work_slot VALUES ('CA-EMPLOYEE-1',480,720),('CA-EMPLOYEE-1',780,1020)");
        db.update("""
            INSERT INTO ot_policy_conditions(policy_id)
            VALUES ('SH-EMPLOYEE-1'), ('SH-MANAGER-1'), ('SH-DIRECTOR-1'), ('CA-EMPLOYEE-1')
            """);
        db.update("""
            INSERT INTO ot_calendar VALUES ('SH-DEMO-1', DATE '2025-01-01','HOLIDAY'),
                ('SH-DEMO-1', DATE '2025-01-04','WORK'), ('CA-DEMO-1', DATE '2025-07-04','HOLIDAY')
            """);
    }

    Profile profile(Actor worker, Instant at) {
        var rows = db.query("""
            SELECT p.id,p.zone_id,p.expires_at, (SELECT MIN(v.effective_at) FROM ot_profile v
                WHERE v.assignment_id=p.assignment_id AND v.effective_at>?) AS next_profile
            FROM ot_profile p
            JOIN oa_assignment a ON a.id=p.assignment_id AND a.person_id=p.person_id
                 AND a.dept_id=p.dept_id AND a.role_code=p.role_code AND a.active
            JOIN oa_person u ON u.id=p.person_id AND u.active
            WHERE p.assignment_id=? AND p.person_id=? AND p.dept_id=? AND p.role_code=?
              AND p.effective_at<=? AND (p.expires_at IS NULL OR p.expires_at>?)
            """, (rs, n) -> {
                Instant until = instant(rs, "expires_at"), next = instant(rs, "next_profile");
                // Stop at every new revision, even if the old one was left open by mistake.
                if (next != null && (until == null || next.isBefore(until))) until = next;
                return new Profile(rs.getString("id"), zone(rs.getString("zone_id")), until);
            }, at, worker.assignmentId(), worker.personId(), worker.deptId(),
            worker.role(), at, at);
        if (rows.size() != 1) throw missing();
        return rows.get(0);
    }

    static ZoneId zone(String id) {
        try { return ZoneId.of(id); }
        catch (DateTimeException ex) { throw missing(); }
    }

    Policy policy(Profile profile, LocalDate day) {
        var rows = db.query("""
            SELECT p.*, c.application_allowed, c.minimum_minutes
            FROM ot_profile a JOIN oa_dept d ON d.id=a.dept_id
            JOIN ot_policy p ON p.entity_id=d.entity_id AND p.branch_id=d.branch_id
                AND p.country_code=a.country_code AND p.region_code=a.region_code AND p.zone_id=a.zone_id
                AND p.job_code=a.job_code AND p.grade_code=a.grade_code AND p.work_system=a.work_system
            LEFT JOIN ot_policy_conditions c ON c.policy_id=p.id
            WHERE a.id=? AND p.valid_from<=? AND (p.valid_until IS NULL OR p.valid_until>?)
            """, (rs, n) -> new Policy(rs.getString("id"), rs.getString("calendar_rev"),
                new Caps(rs.getInt("day_cap"), rs.getInt("week_cap"), rs.getInt("month_cap")),
                rs.getInt("work_rate"), rs.getInt("rest_rate"), rs.getInt("holiday_rate"),
                rs.getBoolean("pay_only"), rs.getBoolean("application_allowed"), rs.getInt("minimum_minutes")),
            profile.id(), day, day);
        if (rows.size() != 1 || rows.get(0).minimum() < 1) throw missing();
        return rows.get(0);
    }

    private String kind(Policy policy, LocalDate day) {
        return db.queryForList("SELECT kind FROM ot_calendar WHERE calendar_rev=? AND work_day=?",
            String.class, policy.calendar(), day).stream().findFirst()
            .orElse(day.getDayOfWeek().getValue() >= 6 ? "REST" : "WORK");
    }

    private void checkShift(Slice s) {
        // Include any overnight shift that began on an earlier local date.
        if (!db.queryForList("""
            SELECT r.slot_no FROM ot_roster_day r JOIN ot_profile p ON p.id=r.profile_id
            JOIN ot_profile current_profile ON current_profile.person_id=p.person_id
            WHERE current_profile.id=? AND r.start_at<? AND r.end_at>?
            """, Integer.class, s.profile().id(), s.to(), s.from()).isEmpty()) throw shiftConflict();
        if (!s.kind().equals("WORK") || !db.queryForList("""
            SELECT slot_no FROM ot_roster_day WHERE profile_id=? AND work_day=?
            """, Integer.class, s.profile().id(), s.day()).isEmpty()) return;
        var slots = db.query("SELECT from_minute,to_minute FROM ot_work_slot WHERE policy_id=?",
            (rs, n) -> new int[]{rs.getInt(1), rs.getInt(2)}, s.policy().id());
        if (slots.isEmpty()) throw missing();
        for (var slot : slots) {
            Instant from = s.day().atStartOfDay().plusMinutes(slot[0]).atZone(s.profile().zone())
                .withEarlierOffsetAtOverlap().toInstant();
            Instant to = s.day().atStartOfDay().plusMinutes(slot[1]).atZone(s.profile().zone())
                .withLaterOffsetAtOverlap().toInstant();
            if (from.isBefore(s.to()) && to.isAfter(s.from())) throw shiftConflict();
        }
    }

    // The pilot time module uses Shanghai business days even while an employee is on assignment.
    private void checkLeave(String person, Instant start, Instant end) {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        var conflicts = db.query("""
            SELECT leave_day,segment FROM time_leave WHERE person_id=? AND status IN ('PENDING','APPROVED')
              AND leave_day BETWEEN ? AND ?
            """, (rs, n) -> {
                LocalDate day = rs.getObject("leave_day", LocalDate.class);
                String segment = rs.getString("segment");
                boolean morning = day.atTime(9, 0).atZone(zone).toInstant().isBefore(end)
                    && day.atTime(12, 0).atZone(zone).toInstant().isAfter(start);
                boolean afternoon = day.atTime(13, 0).atZone(zone).toInstant().isBefore(end)
                    && day.atTime(18, 0).atZone(zone).toInstant().isAfter(start);
                return (morning && !segment.equals("PM")) || (afternoon && !segment.equals("AM"));
            }, person, start.atZone(zone).toLocalDate(), end.atZone(zone).toLocalDate());
        if (conflicts.contains(true)) throw new ApiError(409, "OT_OVERLAP");
    }

    List<Slice> resolve(Actor worker, Instant start, Instant end) {
        if (start == null || end == null || !start.isBefore(end)
            || !start.equals(start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))
            || !end.equals(end.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)))
            throw new ApiError(400, "INVALID_INPUT");
        if (Duration.between(start, end).toMinutes() > 720) throw new ApiError(409, "OT_LIMIT");
        checkLeave(worker.personId(), start, end);
        List<Slice> slices = new ArrayList<>();
        for (Instant cursor = start; cursor.isBefore(end);) {
            Profile profile = profile(worker, cursor);
            LocalDate day = cursor.atZone(profile.zone()).toLocalDate();
            Policy policy = policy(profile, day);
            if (!policy.allowed()) throw new ApiError(409, "OT_RESTRICTED");
            Instant limit = day.plusDays(1).atStartOfDay(profile.zone()).toInstant();
            if (profile.until() != null && profile.until().isBefore(limit)) limit = profile.until();
            if (end.isBefore(limit)) limit = end;
            if (!limit.isAfter(cursor) || !limit.equals(limit.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)))
                throw missing();
            Slice slice = new Slice(profile, policy, day, kind(policy, day), cursor, limit);
            checkShift(slice);
            slices.add(slice);
            cursor = limit;
        }
        return slices;
    }
}
