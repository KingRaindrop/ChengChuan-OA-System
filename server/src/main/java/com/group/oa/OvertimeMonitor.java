package com.group.oa;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;

@Component
public class OvertimeMonitor {
    private static final Logger LOG = LoggerFactory.getLogger(OvertimeMonitor.class);
    private final JdbcTemplate db;
    private final Clock clock;
    private final OvertimeService overtime;
    private final TransactionTemplate tx;

    public OvertimeMonitor(JdbcTemplate db, Clock clock, OvertimeService overtime, PlatformTransactionManager tm) {
        this.db=db;
        this.clock=clock;
        this.overtime=overtime;
        this.tx=new TransactionTemplate(tm);
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void scan() {
        for (var id : overtime.due(128)) {
            try {
                tx.executeWithoutResult(status -> {
                    if (!overtime.automatic(id)) return;
                    var event=UUID.randomUUID().toString();
                    var at=clock.instant();
                    db.update("INSERT INTO oa_audit VALUES (?,?,'overtime.auto',NULL,NULL,NULL,?,'OK',?)",
                        event,event,id,at);
                    db.update("INSERT INTO oa_outbox(id,created_at) VALUES (?,?)",event,at);
                });
            } catch (RuntimeException ex) {
                LOG.warn("Overtime verification deferred ({})",ex.getClass().getSimpleName());
            }
        }
    }
}
