package com.group.oa;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

import static com.group.oa.OvertimePolicyResolver.*;

@Service
public class OvertimeRules {
    public record Part(LocalDate day, String kind, int minutes, int rateMilli) {}
    public record Plan(int minutes, boolean canComp, boolean canPay, List<String> flags, List<Part> parts) {}
    public record Check(int minutes, List<String> flags) {}
    private record Calculation(Plan plan, List<Slice> slices, int minimum) {}
    private record Request(String person, String seat, String dept, Instant start, Instant end, String source) {}
    private record Limit(String unit, Instant from, Instant to, int cap) {}

    record Span(Instant from, Instant to) {
        boolean overlaps(Span other) { return from.isBefore(other.to) && to.isAfter(other.from); }
        Span clip(Span other) {
            return new Span(from.isAfter(other.from) ? from : other.from, to.isBefore(other.to) ? to : other.to);
        }
        Duration length() { return Duration.between(from, to); }
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final OvertimePolicyResolver resolver;
    private final OvertimePolicyEvidence evidence;

    public OvertimeRules(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
        this.resolver = new OvertimePolicyResolver(db);
        this.evidence = new OvertimePolicyEvidence(db, clock);
    }

    public void seed() { resolver.seed(); }

    public ZoneId zone(Actor actor) { return resolver.profile(actor, clock.instant()).zone(); }

    private Policy currentPolicy(Actor actor) {
        Instant now = clock.instant();
        Profile profile = resolver.profile(actor, now);
        return resolver.policy(profile, now.atZone(profile.zone()).toLocalDate());
    }

    public int monthCap(Actor actor) { return currentPolicy(actor).caps().month(); }

    public boolean allowsApplication(Actor actor) {
        if (!Set.of("EMPLOYEE", "MANAGER").contains(actor.role())) return false;
        try { return currentPolicy(actor).allowed(); }
        catch (ApiError missingProfile) { return false; }
    }

    public int monthMinutes(String personId) {
        Instant now = clock.instant();
        var zones = db.queryForList("""
            SELECT p.zone_id FROM ot_profile p JOIN oa_assignment a ON a.id=p.assignment_id
            WHERE p.person_id=? AND a.person_id=p.person_id AND a.active
              AND p.effective_at<=? AND (p.expires_at IS NULL OR p.expires_at>?)
            ORDER BY p.assignment_id
            """, String.class, personId, now, now);
        if (zones.isEmpty()) return 0;
        return monthMinutes(personId, OvertimePolicyResolver.zone(zones.get(0)));
    }

    int monthMinutes(String personId, ZoneId zone) {
        // Use the same month boundary as the selected seat's cap, across all of the person's seats.
        LocalDate first = clock.instant().atZone(zone).toLocalDate().withDayOfMonth(1);
        Span month = new Span(first.atStartOfDay(zone).toInstant(), first.plusMonths(1).atStartOfDay(zone).toInstant());
        Duration total = covered(occupied(personId, month), month);
        // Show any fraction as an occupied minute. The actual cap comparison uses exact instants.
        return Math.toIntExact(total.toMinutes() + (total.equals(Duration.ofMinutes(total.toMinutes())) ? 0 : 1));
    }

    private static ApiError conflict() { return new ApiError(409, "CONFLICT"); }
    private static ApiError forbidden() { return new ApiError(403, "FORBIDDEN"); }

    private void lockPerson(String id) {
        if (db.queryForList("SELECT person_id FROM time_account WHERE person_id=? FOR UPDATE",
            String.class, id).isEmpty()) throw forbidden();
    }

    private Request lockRequest(String id, String person) {
        lockPerson(person);
        return db.query("""
            SELECT person_id,assignment_id,dept_id,start_at,end_at,source_id FROM ot_request
            WHERE id=? AND person_id=? FOR UPDATE
            """, (rs, n) -> new Request(rs.getString("person_id"), rs.getString("assignment_id"),
            rs.getString("dept_id"), instant(rs, "start_at"), instant(rs, "end_at"), rs.getString("source_id")),
            id, person).stream().findFirst().orElseThrow(OvertimeRules::forbidden);
    }

    private Request lockRequest(String id) {
        String person = db.queryForList("SELECT person_id FROM ot_request WHERE id=?", String.class, id)
            .stream().findFirst().orElseThrow(OvertimeRules::forbidden);
        return lockRequest(id, person);
    }

    private Request lockWorker(String id, Actor actor) {
        Request row = lockRequest(id, actor.personId());
        if (!row.seat().equals(actor.assignmentId()) || !row.dept().equals(actor.deptId())) throw forbidden();
        return row;
    }

    static List<Span> merge(List<Span> spans) {
        List<Span> result = new ArrayList<>();
        for (Span next : spans.stream().sorted(Comparator.comparing(Span::from)).toList()) {
            if (result.isEmpty() || next.from().isAfter(result.get(result.size() - 1).to())) {
                result.add(next);
            } else {
                int i = result.size() - 1;
                if (next.to().isAfter(result.get(i).to())) result.set(i, new Span(result.get(i).from(), next.to()));
            }
        }
        return result;
    }

    static Duration covered(List<Span> merged, Span window) {
        return merged.stream().filter(s -> s.overlaps(window)).map(s -> s.clip(window).length())
            .reduce(Duration.ZERO, Duration::plus);
    }

    private List<Span> occupied(String person, Span range) {
        return merge(db.query("""
            SELECT start_at,end_at FROM ot_occupied WHERE person_id=? AND start_at<? AND end_at>?
            """, (rs, n) -> new Span(instant(rs, "start_at"), instant(rs, "end_at")),
            person, range.to(), range.from()));
    }

    private static void limits(Set<Limit> out, LocalDate day, ZoneId zone, Caps caps) {
        LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate first = day.withDayOfMonth(1);
        out.add(new Limit("DAY", day.atStartOfDay(zone).toInstant(),
            day.plusDays(1).atStartOfDay(zone).toInstant(), caps.day()));
        out.add(new Limit("WEEK", monday.atStartOfDay(zone).toInstant(),
            monday.plusWeeks(1).atStartOfDay(zone).toInstant(), caps.week()));
        out.add(new Limit("MONTH", first.atStartOfDay(zone).toInstant(),
            first.plusMonths(1).atStartOfDay(zone).toInstant(), caps.month()));
    }

    private void checkRisk(String person, Span proposed, List<Slice> slices, Set<String> flags) {
        // The extra days include the longest calendar month even across zones and DST transitions.
        Span horizon = new Span(proposed.from().minus(Duration.ofDays(34)), proposed.to().plus(Duration.ofDays(34)));
        List<Span> existing = occupied(person, horizon);
        if (existing.stream().anyMatch(s -> s.overlaps(proposed))) throw new ApiError(409, "OT_OVERLAP");
        Set<Limit> windows = new LinkedHashSet<>();
        for (Slice s : slices) limits(windows, s.day(), s.profile().zone(), s.policy().caps());
        // Preserve the limits of occupied intervals even when the other seat uses a different policy.
        db.query("""
            SELECT DISTINCT work_day,zone_id,day_cap,week_cap,month_cap FROM ot_slice
            WHERE person_id=? AND slice_state<>'RELEASED' AND start_at<? AND end_at>?
            ORDER BY work_day,zone_id,day_cap,week_cap,month_cap
            """, rs -> {
                limits(windows, rs.getObject("work_day", LocalDate.class),
                    OvertimePolicyResolver.zone(rs.getString("zone_id")),
                    new Caps(rs.getInt("day_cap"), rs.getInt("week_cap"), rs.getInt("month_cap")));
            }, person, horizon.to(), horizon.from());
        for (Limit limit : windows) {
            Span interval = new Span(limit.from(), limit.to());
            if (!proposed.overlaps(interval)) continue;
            Duration total = covered(existing, interval).plus(proposed.clip(interval).length());
            Duration cap = Duration.ofMinutes(limit.cap());
            if (total.compareTo(cap) > 0) throw new ApiError(409, "OT_LIMIT");
            if (total.multipliedBy(5).compareTo(cap.multipliedBy(4)) >= 0)
                flags.add(limit.unit() + "_NEAR_LIMIT");
        }
    }

    private Calculation calculate(Actor worker, Instant start, Instant end) {
        List<Slice> slices = resolver.resolve(worker, start, end);
        int minutes = Math.toIntExact(Duration.between(start, end).toMinutes());
        int minimum = slices.stream().mapToInt(s -> s.policy().minimum()).max().orElseThrow();
        if (minutes < minimum) throw new ApiError(409, "OT_MINIMUM");
        Set<String> flags = new LinkedHashSet<>();
        if (slices.stream().map(Slice::day).distinct().count() > 1) flags.add("CROSS_DAY");
        if (slices.stream().anyMatch(s -> s.kind().equals("HOLIDAY"))) flags.add("HOLIDAY");
        checkRisk(worker.personId(), new Span(start, end), slices, flags);
        List<Part> parts = slices.stream()
            .map(s -> new Part(s.day(), s.kind(), s.minutes(), s.policy().rate(s.kind()))).toList();
        boolean comp = !flags.contains("HOLIDAY") && slices.stream().noneMatch(s -> s.policy().payOnly());
        return new Calculation(new Plan(minutes, comp, true, List.copyOf(flags), parts), slices, minimum);
    }

    public Plan plan(Actor worker, Instant start, Instant end) {
        return calculate(worker, start, end).plan();
    }

    public void reserve(String id, Actor worker, Plan plan) {
        Request request = lockWorker(id, worker);
        if (!db.queryForList("SELECT slice_no FROM ot_slice WHERE request_id=?", Integer.class, id).isEmpty())
            throw conflict();
        Calculation result = calculate(worker, request.start(), request.end());
        if (!result.plan().equals(plan)) throw conflict();
        db.update("INSERT INTO ot_request_terms(request_id,minimum_minutes) VALUES (?,?)", id, result.minimum());
        List<Span> breaks = new ArrayList<>();
        int index = 0;
        for (Slice s : result.slices()) {
            Policy p = s.policy();
            db.update("""
                INSERT INTO ot_slice(request_id,slice_no,person_id,profile_id,policy_id,calendar_rev,zone_id,
                    work_day,kind,rate_milli,day_cap,week_cap,month_cap,start_at,end_at,planned_minutes,slice_state)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'RESERVED')
                """, id, index++, request.person(), s.profile().id(), p.id(), p.calendar(), s.profile().zone().getId(),
                s.day(), s.kind(), p.rate(s.kind()), p.caps().day(), p.caps().week(), p.caps().month(),
                s.from(), s.to(), s.minutes());
            Span slice = new Span(s.from(), s.to());
            breaks.addAll(db.query("""
                SELECT start_at,end_at FROM ot_policy_break WHERE policy_id=? AND start_at<? AND end_at>?
                """, (rs, n) -> new Span(instant(rs, "start_at"), instant(rs, "end_at")).clip(slice),
                p.id(), s.to(), s.from()));
        }
        for (Span meal : merge(breaks)) {
            db.update("INSERT INTO ot_request_break(request_id,start_at,end_at) VALUES (?,?,?)",
                id, meal.from(), meal.to());
        }
        db.update("INSERT INTO ot_occupied(request_id,person_id,start_at,end_at) VALUES (?,?,?,?)",
            id, request.person(), request.start(), request.end());
    }

    public void release(String id) {
        lockRequest(id);
        if (db.update("UPDATE ot_slice SET slice_state='RELEASED' WHERE request_id=? AND slice_state='RESERVED'",
                id) == 0) throw conflict();
        db.update("DELETE FROM ot_occupied WHERE request_id=?", id);
    }

    public Check verify(String id, Actor worker, Instant start, Instant end) {
        Request request = lockWorker(id, worker);
        if (!start.equals(request.start()) || !end.equals(request.end()) || end.isAfter(clock.instant())) throw conflict();
        return evidence.observe(id, worker, request.source(), new Span(start, end));
    }

    public void confirm(String id) {
        Request request = lockRequest(id);
        List<String> checks = db.queryForList("""
            SELECT DISTINCT check_id FROM ot_slice WHERE request_id=? AND slice_state='RESERVED'
            """, String.class, id);
        if (checks.size() != 1 || checks.get(0) == null) throw conflict();
        List<Span> spans = db.query("""
            SELECT s.start_at,s.end_at FROM ot_observed_span s JOIN ot_observation o ON o.id=s.check_id
            WHERE o.request_id=? AND s.check_id=? AND s.evidence_type='COVERED' ORDER BY s.start_at
            """, (rs, n) -> new Span(instant(rs, "start_at"), instant(rs, "end_at")), id, checks.get(0));
        int recorded = db.queryForObject("SELECT COALESCE(SUM(verified_minutes),0) FROM ot_slice WHERE request_id=?",
            Integer.class, id);
        if (recorded <= 0 || covered(spans, new Span(request.start(), request.end())).toMinutes() != recorded)
            throw conflict();
        for (Span span : spans) {
            if (span.from().isBefore(request.start()) || span.to().isAfter(request.end())) throw conflict();
        }
        if (db.update("UPDATE ot_slice SET slice_state='CONFIRMED' WHERE request_id=? AND slice_state='RESERVED'",
                id) == 0) throw conflict();
        db.update("DELETE FROM ot_occupied WHERE request_id=?", id);
        for (Span span : spans) {
            db.update("INSERT INTO ot_occupied(request_id,person_id,start_at,end_at) VALUES (?,?,?,?)",
                id, request.person(), span.from(), span.to());
        }
    }

    public List<Part> parts(String id) {
        return db.query("""
            SELECT work_day,kind,rate_milli,
                CASE WHEN slice_state='CONFIRMED' THEN verified_minutes ELSE planned_minutes END AS billable
            FROM ot_slice WHERE request_id=? ORDER BY slice_no
            """, (rs, n) -> new Part(rs.getObject("work_day", LocalDate.class),
            rs.getString("kind"), rs.getInt("billable"), rs.getInt("rate_milli")), id)
            .stream().filter(part -> part.minutes() > 0).toList();
    }
}
