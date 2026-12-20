package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:seal_loan_monitor;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@Transactional
class SealLoanMonitorTest {
    @Autowired SealService service;
    @Autowired SealLoanMonitor monitor;
    @Autowired SealJournal journal;
    @Autowired Directory directory;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Clock clock;
    @Autowired PlatformTransactionManager transactions;

    private static final String DOCUMENT = "仅供监视器测试的外借文件";

    private String act(String seat, String action, Map<String, ?> body) {
        return service.command(directory.require(seat), "seal." + action, json.valueToTree(body)).get("id");
    }

    private String borrow(Instant due) {
        String id = act("a1", "apply", Map.of("sealId", "A-DEPT", "mode", "LOAN", "count", 1,
            "title", "仅测试借出", "body", DOCUMENT, "dueAt", due.toString()));
        for (String approver : new String[]{"ma", "dir"}) {
            act(approver, "decide", Map.of("id", id, "decision", "APPROVE"));
        }
        act("a2", "execute", Map.of("id", id, "beforeText", DOCUMENT));
        return id;
    }

    private void giveBack(String id) {
        act("a2", "return", Map.of("id", id, "actualCount", 1, "afterText", DOCUMENT));
    }

    private Instant deadline() {
        return clock.instant().plusSeconds(7200).truncatedTo(ChronoUnit.SECONDS);
    }

    private SealLoanMonitor at(Instant when) {
        return new SealLoanMonitor(db, Clock.fixed(when, ZoneOffset.UTC),journal);
    }

    private int count(String id) {
        return db.queryForObject("SELECT COUNT(*) FROM seal_alert WHERE request_id=?", Integer.class, id);
    }

    private void assertSingleEvent(String id) {
        assertEquals(1, count(id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM seal_event WHERE object_id=? AND event_code='SEAL_OVERDUE' AND emp_no=''",Integer.class,id));
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM seal_alert a
            JOIN oa_audit e ON e.event_id=a.id JOIN oa_outbox o ON o.id=a.id
            WHERE a.request_id=? AND a.seal_id='A-DEPT' AND a.event_type='SEAL_OVERDUE'
              AND e.object_id=a.request_id AND e.event_type=a.event_type AND e.outcome='ALERTED'
              AND e.person_id IS NULL AND e.emp_no IS NULL AND e.assignment_id IS NULL
              AND e.request_id LIKE 'monitor-%' AND e.created_at=a.created_at
              AND o.created_at=a.created_at AND o.published_at IS NULL
            """, Integer.class, id));
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM oa_audit WHERE object_id=? AND event_type='SEAL_OVERDUE'
            """, Integer.class, id));
    }

    @Test
    void dueBoundaryProducesOneSystemEventAcrossRepeatedScans() {
        Instant due = deadline();
        String id = borrow(due);
        monitor.scan();
        at(due.minus(1, ChronoUnit.MICROS)).scan();
        assertEquals(0, count(id));
        at(due).scan();
        at(due.plusSeconds(30)).scan();
        assertSingleEvent(id);
        assertEquals("LOANED", db.queryForObject("SELECT stage FROM seal_request WHERE id=?", String.class, id));
        giveBack(id);
        at(due.plusSeconds(60)).scan();
        assertSingleEvent(id);
    }

    @Test
    void alreadyReturnedSealIsNotReportedByLaterScan() {
        Instant due = deadline();
        String id = borrow(due);
        giveBack(id);
        at(due.plusSeconds(30)).scan();
        assertEquals(0, count(id));
        assertEquals(0, db.queryForObject("""
            SELECT COUNT(*) FROM oa_audit WHERE object_id=? AND event_type='SEAL_OVERDUE'
            """, Integer.class, id));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentWorkersUseIndependentTransactionsButShareOneAlert() throws Exception {
        Instant due = deadline();
        String id = borrow(due);
        var tx = new TransactionTemplate(transactions);
        var pool = Executors.newFixedThreadPool(2);
        var barrier = new CyclicBarrier(2);
        Callable<Void> scan = () -> {
            SealLoanMonitor worker = at(due);
            barrier.await(10, TimeUnit.SECONDS);
            tx.executeWithoutResult(status -> worker.scan());
            return null;
        };
        try {
            var first = pool.submit(scan);
            var second = pool.submit(scan);
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            assertSingleEvent(id);
        } finally {
            pool.shutdownNow();
            giveBack(id);
        }
    }
}
