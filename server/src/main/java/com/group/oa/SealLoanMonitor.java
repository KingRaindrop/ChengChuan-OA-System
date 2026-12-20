package com.group.oa;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Component
@EnableScheduling
public class SealLoanMonitor {
    private record Candidate(String seal, String request) {}
    private final JdbcTemplate db;
    private final Clock clock;

    private final SealJournal journal;
    public SealLoanMonitor(JdbcTemplate db, Clock clock, SealJournal journal) {
        this.journal = journal;
        this.db = db;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    @Transactional
    public void scan() {
        OffsetDateTime now = clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        // No lock on the discovery query. Acquire seal locks in the same order on every worker.
        var candidates = db.query("""
            SELECT r.seal_id,r.id FROM seal_request r
            WHERE r.stage='LOANED' AND r.use_mode='LOAN' AND r.due_at<=?
              AND NOT EXISTS (SELECT 1 FROM seal_alert a WHERE a.request_id=r.id)
            ORDER BY r.seal_id,r.id LIMIT 128
            """, (rs, n) -> new Candidate(rs.getString(1), rs.getString(2)), now);
        if (candidates.isEmpty()) return;
        String batch = "monitor-" + UUID.randomUUID();
        for (Candidate item : candidates) {
            if (db.queryForList("SELECT id FROM seal_registry WHERE id=? FOR UPDATE",
                    String.class, item.seal()).isEmpty()) continue;
            // A return or another monitor may have committed while we were waiting.
            var due = db.query("""
                SELECT due_at FROM seal_request
                WHERE id=? AND seal_id=? AND stage='LOANED' AND use_mode='LOAN' AND due_at<=?
                FOR UPDATE
                """, (rs, n) -> rs.getObject(1, OffsetDateTime.class), item.request(), item.seal(), now);
            if (due.isEmpty() || !db.queryForList("SELECT id FROM seal_alert WHERE request_id=?",
                    String.class, item.request()).isEmpty()) continue;
            String event = "SA-" + UUID.randomUUID();
            // System actor. Do not copy the borrower, keeper, title or document into operational events.
            db.update("""
                INSERT INTO oa_audit(event_id,request_id,event_type,person_id,emp_no,assignment_id,
                                     object_id,outcome,created_at)
                VALUES (?,?,'SEAL_OVERDUE',NULL,NULL,NULL,?,'ALERTED',?)
                """, event, batch, item.request(), now);
            db.update("""
                INSERT INTO seal_alert(id,request_id,seal_id,event_type,due_at,created_at)
                VALUES (?,?,?,'SEAL_OVERDUE',?,?)
                """, event, item.request(), item.seal(), due.get(0), now);
            db.update("INSERT INTO oa_outbox(id,created_at) VALUES (?,?)", event, now);
            journal.systemEvent(item.seal(),item.request(),"SEAL_OVERDUE","due="+due.get(0).toInstant());
        }
    }
}
