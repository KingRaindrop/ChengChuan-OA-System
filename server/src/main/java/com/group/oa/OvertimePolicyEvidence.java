package com.group.oa;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.*;
import java.util.*;

import static com.group.oa.OvertimePolicyResolver.instant;
import static com.group.oa.OvertimeRules.*;

/** Evidence is server-side only. Approval and settlement use the clipped, non-overlapping intervals. */
final class OvertimePolicyEvidence {
    private record Observation(String type, String id, String endId, Instant from, Instant to) {}
    private record Stamp(String id, LocalDate day, String shift, String direction, Instant at) {}
    private record WorkPart(int number, Span span) {}
    private final JdbcTemplate db;
    private final Clock clock;

    OvertimePolicyEvidence(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private List<Observation> punches(String person, Span request) {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate first = request.from().atZone(zone).toLocalDate();
        LocalDate last = request.to().minusNanos(1).atZone(zone).toLocalDate();
        List<Stamp> stamps = db.query("""
            SELECT id,shift_day,shift_code,direction,punched_at FROM time_punch
            WHERE person_id=? AND shift_day BETWEEN ? AND ? ORDER BY shift_day,shift_code,direction
            """, (rs, n) -> new Stamp(rs.getString("id"), rs.getObject("shift_day", LocalDate.class),
            rs.getString("shift_code"), rs.getString("direction"), instant(rs, "punched_at")),
            person, first.minusDays(1), last);
        Map<String, Map<String, Stamp>> shifts = new LinkedHashMap<>();
        for (Stamp stamp : stamps) shifts.computeIfAbsent(stamp.day() + "/" + stamp.shift(),
            key -> new HashMap<>()).put(stamp.direction(), stamp);
        List<Observation> result = new ArrayList<>();
        for (var pair : shifts.values()) {
            Stamp in = pair.get("IN"), out = pair.get("OUT");
            if (pair.values().iterator().next().day().isBefore(first)
                && (out == null || !out.at().isAfter(request.from()))) continue;
            result.add(new Observation("PUNCH", in == null ? null : in.id(), out == null ? null : out.id(),
                in == null ? null : in.at(), out == null ? null : out.at()));
        }
        return result;
    }

    private List<Observation> read(Actor worker, String source, Span request) {
        if (source != null) {
            var site = db.query("""
                SELECT id,start_at,end_at FROM ot_site_evidence
                WHERE source_id=? AND person_id=? AND assignment_id=? ORDER BY start_at,id
                """, (rs, n) -> new Observation("SITE", rs.getString("id"), null,
                instant(rs, "start_at"), instant(rs, "end_at")),
                source, worker.personId(), worker.assignmentId());
            if (!site.isEmpty()) return new ArrayList<>(site);
        }
        return punches(worker.personId(), request);
    }

    private List<Span> netOfBreaks(String requestId, List<Span> worked) {
        List<Span> breaks = db.query("""
            SELECT start_at,end_at FROM ot_request_break WHERE request_id=? ORDER BY start_at
            """, (rs, n) -> new Span(instant(rs, "start_at"), instant(rs, "end_at")), requestId);
        if (breaks.isEmpty()) return worked;
        List<Span> net = new ArrayList<>();
        for (Span observed : worked) {
            Instant cursor = observed.from();
            for (Span meal : breaks) {
                if (!meal.overlaps(observed)) continue;
                Span deduction = meal.clip(observed);
                if (cursor.isBefore(deduction.from())) net.add(new Span(cursor, deduction.from()));
                if (cursor.isBefore(deduction.to())) cursor = deduction.to();
            }
            if (cursor.isBefore(observed.to())) net.add(new Span(cursor, observed.to()));
        }
        return net;
    }

    Check observe(String id, Actor worker, String source, Span request) {
        List<WorkPart> parts = db.query("""
            SELECT slice_no,start_at,end_at FROM ot_slice WHERE request_id=? AND slice_state='RESERVED'
            ORDER BY slice_no FOR UPDATE
            """, (rs, n) -> new WorkPart(rs.getInt("slice_no"),
                new Span(instant(rs, "start_at"), instant(rs, "end_at"))), id);
        if (parts.isEmpty()) throw new ApiError(409, "CONFLICT");
        Instant now = clock.instant();
        List<Observation> rows = read(worker, source, request);
        Set<String> flags = new LinkedHashSet<>();
        if (rows.isEmpty()) flags.add("MISSING_PUNCH");
        List<Span> actual = new ArrayList<>();
        for (Observation row : rows) {
            if (row.from() == null || row.to() == null) flags.add("MISSING_PUNCH");
            else if (!row.from().isBefore(row.to()) || row.to().isAfter(now)) flags.add("INVALID_PUNCH");
            else actual.add(new Span(row.from(), row.to()));
        }
        List<Span> union = merge(actual);
        List<Span> clipped = union.stream().filter(span -> span.overlaps(request)).map(span -> span.clip(request)).toList();
        Duration total = union.stream().map(Span::length).reduce(Duration.ZERO, Duration::plus);
        Duration presence = covered(clipped, request);
        if (!union.isEmpty() && clipped.isEmpty()) flags.add("NO_OVERLAP");
        if (!clipped.isEmpty() && presence.compareTo(request.length()) < 0) flags.add("PARTIAL_PUNCH");
        if (union.stream().anyMatch(span -> span.overlaps(request) && (span.to().isAfter(request.to())
                || (source != null && span.from().isBefore(request.from())))))
            flags.add("EXCESS_PUNCH");
        List<Span> net = netOfBreaks(id, clipped);
        Duration eligible = covered(net, request);
        int minimum = db.queryForObject("SELECT minimum_minutes FROM ot_request_terms WHERE request_id=?",
            Integer.class, id);
        if (eligible.compareTo(presence) < 0) flags.add("MEAL_DEDUCTED");
        if (!presence.isZero() && eligible.compareTo(Duration.ofMinutes(minimum)) < 0) flags.add("BELOW_MINIMUM");
        String check = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO ot_observation(id,request_id,captured_at,actual_micros,covered_micros,flags)
            VALUES (?,?,?,?,?,?)
            """, check, id, now, micros(total), micros(eligible), String.join(",", flags));
        for (Span span : net) rows.add(new Observation("COVERED", null, null, span.from(), span.to()));
        int index = 0;
        for (Observation row : rows) {
            db.update("""
                INSERT INTO ot_observed_span(check_id,ordinal_no,evidence_type,evidence_id,end_evidence_id,start_at,end_at)
                VALUES (?,?,?,?,?,?,?)
                """, check, index++, row.type(), row.id(), row.endId(), row.from(), row.to());
        }
        // Round only once over the entire settlement. The risk ledger retains all fractions of a minute.
        Duration cumulative = Duration.ZERO;
        int billed = 0;
        for (WorkPart part : parts) {
            cumulative = cumulative.plus(covered(net, part.span()));
            int count = Math.toIntExact(cumulative.toMinutes());
            db.update("UPDATE ot_slice SET check_id=?,verified_minutes=? WHERE request_id=? AND slice_no=?",
                check, count - billed, id, part.number());
            billed = count;
        }
        return new Check(billed, List.copyOf(flags));
    }

    private static long micros(Duration duration) {
        return Math.addExact(Math.multiplyExact(duration.getSeconds(), 1_000_000L), duration.getNano() / 1000L);
    }
}
