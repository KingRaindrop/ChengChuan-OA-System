package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.group.oa.CollabService.fields;
import static com.group.oa.CollabService.invalid;

/** A ticket only carries a catalogued symptom and location. No arbitrary recipient or free-text channel. */
final class CollabDesk {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;

    CollabDesk(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
    }

    void seed() {
        for (String site : List.of("SH-A03","SH-B08")) {
            for (String category : List.of("OA","VPN","LIGHT","AC")) {
                boolean it = "OA".equals(category) || "VPN".equals(category);
                String queue = site + "-" + (it ? "IT" : "FM") + "-" + category;
                db.update("INSERT INTO collab_route VALUES (?,?,?,?)", site, category, queue, it ? "mb" : "ma");
            }
        }
        create("a1", "SH-A03", "LIGHT");
        create("a2", "SH-A03", "LIGHT");
        create("ma", "SH-B08", "VPN");
    }

    record Route(String site, String category, String queue) {}
    record Receipt(String id, String incidentId, String site, String category, String queue,
                   String state, String createdAt, String updatedAt, boolean p0) {}
    record Incident(String id, String site, String category, String queue, String state,
                    int reports, String createdAt) {}

    void addView(Actor me, Map<String,Object> out, String scope) {
        boolean duty = SupportService.onDuty(db, me.assignmentId());
        out.put("canMonitor", duty);
        out.put("routes", db.query("SELECT site, category, queue_code FROM collab_route WHERE category<>'DIAGNOSTIC' ORDER BY site,category",
            (rs,n) -> new Route(rs.getString(1), rs.getString(2), rs.getString(3))));
        out.put("tickets", db.query("""
            SELECT t.id, i.id, i.site, i.category, r.queue_code, i.state, t.created_at, i.updated_at, t.confirmed_at, i.p0
              FROM collab_ticket t JOIN collab_incident i ON t.incident_id=i.id
              JOIN collab_route r ON i.site=r.site AND i.category=r.category
             WHERE t.reporter=? AND (i.category<>'DIAGNOSTIC' OR EXISTS
                (SELECT 1 FROM oa_diagnostic d WHERE d.ticket_id=t.id AND d.owner_scope=?))
             ORDER BY t.created_at DESC
            """, (rs,n) -> {
                Timestamp confirmed = rs.getTimestamp(9);
                return new Receipt(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), confirmed == null ? rs.getString(6) : "CLOSED",
                    rs.getTimestamp(7).toInstant().toString(),
                    (confirmed == null ? rs.getTimestamp(8) : confirmed).toInstant().toString(),rs.getBoolean(10));
            }, me.assignmentId(),scope));
        out.put("incidents", db.query("""
            SELECT i.id, i.site, i.category, r.queue_code, i.state,
                   (SELECT count(*) FROM collab_ticket t WHERE t.incident_id=i.id), i.created_at
              FROM collab_incident i JOIN collab_route r ON r.site=i.site AND r.category=i.category
             WHERE r.handler=? AND i.state<>'RESOLVED' AND (i.category<>'DIAGNOSTIC' OR ?) ORDER BY i.created_at
            """, (rs,n) -> new Incident(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getInt(6), rs.getTimestamp(7).toInstant().toString()), me.assignmentId(), duty));
    }

    Object command(Actor me, String action, JsonNode body, String scope) {
        if ("collab.ticket".equals(action)) {
            fields(body, "site", "category");
            if ("DIAGNOSTIC".equals(Inputs.text(body, "category", 32))) throw denied();
            return Map.of("id", create(me.assignmentId(), Inputs.text(body, "site", 32),
                Inputs.text(body, "category", 32)));
        }
        if ("collab.progress".equals(action)) {
            fields(body, "id", "state");
            String id = Inputs.text(body, "id", 64);
            String next = Inputs.text(body, "state", 16);
            String expected = switch (next) {
                case "PROCESSING" -> "OPEN";
                case "RESOLVED" -> "PROCESSING";
                default -> throw invalid();
            };
            if (db.queryForList("""
                SELECT i.id FROM collab_incident i JOIN collab_route r ON i.site=r.site AND i.category=r.category
                 WHERE r.handler=? AND i.id=? AND (i.category<>'DIAGNOSTIC' OR ?) FOR UPDATE
                """, String.class, me.assignmentId(), id, SupportService.onDuty(db,me.assignmentId())).isEmpty()) throw denied();
            int changed = db.update("UPDATE collab_incident SET state=?, updated_at=? WHERE id=? AND state=?",
                next, Timestamp.from(clock.instant()), id, expected);
            if (changed != 1) throw changed();
            return Map.of("id",id);
        }
        fields(body, "id");
        String id = Inputs.text(body, "id", 64);
        if (db.queryForList("""
            SELECT t.id FROM collab_ticket t JOIN collab_incident i ON i.id=t.incident_id
             WHERE t.id=? AND t.reporter=? AND (i.category<>'DIAGNOSTIC' OR EXISTS
                (SELECT 1 FROM oa_diagnostic d WHERE d.ticket_id=t.id AND d.owner_scope=?))
            """,String.class,id,me.assignmentId(),scope).isEmpty()) throw denied();
        int changed = db.update("""
            UPDATE collab_ticket SET confirmed_at=? WHERE id=? AND reporter=? AND confirmed_at IS NULL
             AND incident_id IN (SELECT id FROM collab_incident WHERE state='RESOLVED')
            """, Timestamp.from(clock.instant()), id, me.assignmentId());
        if (changed != 1) throw changed();
        return Map.of("id",id);
    }

    private String create(String reporter, String site, String category) {
        return create(reporter,site,category,"",null);
    }

    String diagnostic(String reporter, String symptom, String scope) {
        return create(reporter,"OA-SERVICE","DIAGNOSTIC",symptom,scope);
    }

    private String create(String reporter, String site, String category, String symptom, String scope) {
        // Serialize joins to a site/category, keeping simultaneous reports at other locations independent.
        List<String> handlers = db.queryForList("SELECT handler FROM collab_route WHERE site=? AND category=? FOR UPDATE",
            String.class, site, category);
        if (!symptom.isEmpty() && (handlers.isEmpty() || !SupportService.onDuty(db,handlers.get(0))))
            throw new ApiError(503,"SUPPORT_UNAVAILABLE");
        if (handlers.isEmpty()) throw invalid();
        directory.require(handlers.get(0));
        Instant now = clock.instant();
        List<String> recent = db.queryForList("""
            SELECT id FROM collab_incident WHERE site=? AND category=? AND symptom=? AND state<>'RESOLVED'
             AND created_at>? ORDER BY created_at DESC LIMIT 1 FOR UPDATE
            """, String.class, site, category, symptom, Timestamp.from(now.minusSeconds(300)));
        // A reassigned seat must never pick up a receipt from its former scope.
        if (scope!=null && !recent.isEmpty() && !db.queryForList("""
            SELECT t.id FROM collab_ticket t JOIN oa_diagnostic d ON d.ticket_id=t.id
             WHERE t.incident_id=? AND t.reporter=? AND d.owner_scope<>?
            """,String.class,recent.get(0),reporter,scope).isEmpty()) recent=List.of();
        String incident;
        if (recent.isEmpty()) {
            incident = "INC-" + UUID.randomUUID();
            db.update("INSERT INTO collab_incident(id,site,category,state,created_at,updated_at,symptom) VALUES (?,?,?,'OPEN',?,?,?)", incident,
                site, category, Timestamp.from(now), Timestamp.from(now), symptom);
        } else {
            incident = recent.get(0);
            List<String> mine = db.queryForList("SELECT id FROM collab_ticket WHERE reporter=? AND incident_id=?",
                String.class, reporter, incident);
            if (!mine.isEmpty()) return mine.get(0);
        }
        String id = "SR-" + UUID.randomUUID();
        db.update("INSERT INTO collab_ticket VALUES (?,?,?,?,NULL)", id, incident, reporter, Timestamp.from(now));
        return id;
    }

    private static ApiError changed() { return new ApiError(409, "TICKET_CHANGED"); }
    private static ApiError denied() { return new ApiError(403, "TICKET_DENIED"); }
}
