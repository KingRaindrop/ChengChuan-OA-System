package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:records-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000")
@Transactional
class RecordsGovernanceTest {
    @Autowired RecordsGovernance records;
    @Autowired SealService seals;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired Clock clock;
    @Autowired ObjectMapper mapper;

    private Actor actor(String seat) { return directory.require(seat); }
    private ObjectNode ref(String id) { return mapper.createObjectNode().put("id",id); }
    private String due() { return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))).plusDays(10).toString(); }
    private ObjectNode contract(String id) {
        return ref(id).put("party","S001").put("amount",300).put("due",due()).put("terms","分三次交付");
    }
    private ObjectNode draft(String dept,String targets,int level) {
        return ref("DRAFT-"+dept).put("targets",targets).put("level",level)
            .put("due",due()).put("title","季度清查").put("text","核对并反馈本部门清单");
    }
    private String run(String seat,String action,ObjectNode input) {
        return (String)((Map<?,?>)records.command(actor(seat),"records."+action,input)).get("id");
    }
    private void approve(String seat,String id) { run(seat,"approve",ref(id).put("note","核对通过")); }
    private String freeze() {
        String id=run("a1","create",contract("SERVICE-1"));
        for (String seat : List.of("finance","ma","legal")) approve(seat,id);
        return id;
    }
    private String link(String id) {
        run("a1","link",ref(id));
        return db.queryForObject("SELECT seal_request FROM rec_contract WHERE id=?",String.class,id);
    }
    private void archive(String seal) {
        seals.command(actor("ma"),"seal.decide",ref(seal).put("decision","APPROVE"));
        seals.command(actor("a2"),"seal.execute",ref(seal));
    }
    private GovEntry entry(String seat,String id) {
        return records.view(actor(seat)).stream().filter(e->e.id().equals(id)).findFirst().orElseThrow();
    }
    private void hidden(String seat,String id) {
        assertTrue(records.view(actor(seat)).stream().noneMatch(e->e.id().equals(id)));
    }
    private String stage(String id) {
        return db.queryForObject("SELECT stage FROM rec_contract WHERE id=?",String.class,id);
    }
    private void denied(String code,Runnable action) {
        assertEquals(code,assertThrows(ApiError.class,action::run).code());
    }
    private void post(String seat,String action,String id,String voucher,int amount) {
        run(seat,action,ref(id).put("voucher",voucher).put("amount",amount));
    }

    @Test
    void assignedReviewersOnlyAndANewRevisionStartsWithNoVotes() {
        denied("CONFLICT",()->run("a1","create",contract("GOODS-1").put("party","S099")));
        denied("CONFLICT",()->run("a1","create",contract("GOODS-1").put("party","S00")));
        denied("FORBIDDEN",()->run("a2","create",contract("SERVICE-1")));
        denied("INVALID_INPUT",()->run("a1","create",contract("GOODS-1").put("manager","mb")));
        String id=run("a1","create",contract("GOODS-1"));
        for (String seat : List.of("b1","a2","mb","dir","legal","hr")) hidden(seat,id);
        denied("FORBIDDEN",()->approve("legal",id));
        denied("FORBIDDEN",()->approve("mb",id));
        approve("ma",id);
        denied("FORBIDDEN",()->approve("ma",id));
        hidden("legal",id);
        approve("finance",id);
        assertTrue(entry("legal",id).todo());
        run("legal","rework",ref(id).put("note","重新约定交付"));
        assertEquals("RETURNED",stage(id));
        denied("FORBIDDEN",()->run("b1","revise",contract(id)));
        String replacement=run("a1","revise",contract(id).put("amount",250));
        assertEquals("SUPERSEDED",stage(id));
        assertNotEquals(id,replacement);
        assertTrue(entry("a1",replacement).title().contains("v2"));
        assertTrue(entry("a1",id).detail().contains("300 元"));
        assertTrue(entry("ma",replacement).todo());
        assertTrue(entry("finance",replacement).todo());
        hidden("legal",replacement);
        denied("CONFLICT",()->run("a1","link",ref(replacement)));
        denied("CONFLICT",()->run("a1","revise",contract(id)));
    }

    @Test
    void archivedInternalProofreadBindsTextAndAmountAndCapsEachPosting() {
        String id=freeze();
        denied("INVALID_INPUT",()->run("a1","link",ref(id).put("sealId","A-OFFICIAL")));
        String seal=link(id);
        assertEquals(1,db.queryForObject("""
            SELECT COUNT(*) FROM rec_contract c JOIN seal_request s ON c.seal_request=s.id
            WHERE c.id=? AND s.source_text=c.doc_text AND s.content_digest=c.digest
              AND s.seal_id='A-DEPT' AND s.use_mode='ELECTRONIC'
            """,Integer.class,id));
        denied("CONFLICT",()->run("a1","confirm",ref(id)));
        denied("CONFLICT",()->run("a1","link",ref(id)));
        archive(seal);
        denied("FORBIDDEN",()->run("b1","confirm",ref(id)));
        run("a1","confirm",ref(id));
        denied("FORBIDDEN",()->post("ma","payment",id,"P1",1));
        denied("CONFLICT",()->post("finance","payment",id,"P1",1));
        post("ma","inspect",id,"GR1",100);
        denied("CONFLICT",()->post("ma","inspect",id,"GR2",201));
        post("finance","payment",id,"P1",50);
        denied("CONFLICT",()->post("finance","payment",id,"p1",20));
        denied("CONFLICT",()->post("finance","payment",id,"P2",51));
        post("ma","inspect",id,"GR2",200);
        post("finance","payment",id,"P2",250);
        assertEquals("DONE",stage(id));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM rec_post WHERE contract_id=?",Integer.class,id));
        assertEquals(300,db.queryForObject("SELECT paid_yuan FROM rec_contract WHERE id=?",Integer.class,id));
    }

    @Test
    void alteredContentAndCounterpartySuspensionBlockProgress() {
        String id=freeze();
        db.update("UPDATE rec_counterparty SET approved=FALSE WHERE party_code='S001'");
        denied("CONFLICT",()->run("a1","link",ref(id)));
        db.update("UPDATE rec_counterparty SET approved=TRUE WHERE party_code='S001'");
        db.update("UPDATE rec_contract SET total_yuan=301 WHERE id=?",id);
        denied("CONFLICT",()->run("a1","link",ref(id)));
        db.update("UPDATE rec_contract SET total_yuan=300 WHERE id=?",id);
        String seal=link(id);
        archive(seal);
        db.update("UPDATE seal_request SET source_text='替换' WHERE id=?",seal);
        denied("CONFLICT",()->run("a1","confirm",ref(id)));
        assertEquals("SEALING",stage(id));
    }

    @Test
    void withdrawnSealRequiresNewVersionAndLegalMayStopAnUnexecutedDraft() {
        String id=freeze();
        String seal=link(id);
        denied("CONFLICT",()->run("a1","reopen",ref(id)));
        seals.command(actor("a1"),"seal.decide",ref(seal).put("decision","WITHDRAW"));
        run("a1","reopen",ref(id));
        String revised=run("a1","revise",contract(id));
        for (String seat : List.of("ma","finance","legal")) approve(seat,revised);
        run("legal","stop",ref(revised).put("note","授权撤销"));
        denied("CONFLICT",()->run("a1","link",ref(revised)));
        assertEquals("STOPPED",stage(revised));
    }

    @Test
    void replacementOrRevokedReviewersCannotActOnExistingContracts() {
        String id=run("a1","create",contract("SERVICE-1"));
        db.update("UPDATE rec_grant SET enabled=FALSE WHERE seat_id='finance'");
        hidden("finance",id);
        denied("FORBIDDEN",()->approve("finance",id));
        db.update("UPDATE rec_grant SET enabled=TRUE WHERE seat_id='finance'");
        db.update("UPDATE oa_assignment SET person_id='p1' WHERE id='ma'");
        hidden("ma",id);
        denied("FORBIDDEN",()->approve("ma",id));
        assertEquals("REVIEW",stage(id));
    }

    @Test
    void directedDispatchRequiresLiveClearanceAndTheExactSeat() {
        denied("FORBIDDEN",()->run("ma","draft",draft("A","a2",2)));
        denied("FORBIDDEN",()->run("ma","draft",draft("A","b1",1)));
        denied("INVALID_INPUT",()->run("ma","draft",draft("A","a1,a1",1)));
        String id=run("ma","draft",draft("A","a1",2));
        hidden("a1",id);
        denied("FORBIDDEN",()->run("ma","issue",ref(id)));
        db.update("UPDATE rec_grant SET clearance=1 WHERE seat_id='a1'");
        denied("FORBIDDEN",()->run("dir","issue",ref(id)));
        db.update("UPDATE rec_grant SET clearance=2 WHERE seat_id='a1'");
        run("dir","issue",ref(id));
        assertTrue(entry("a1",id).title().contains("号"));
        for (String seat : List.of("b1","mb","a2","legal","finance","hr")) {
            hidden(seat,id);
            denied("FORBIDDEN",()->run(seat,"receipt",ref(id)));
        }
        db.update("UPDATE rec_grant SET clearance=1 WHERE seat_id='a1'");
        hidden("a1",id);
        denied("FORBIDDEN",()->run("a1","receipt",ref(id)));
    }

    @Test
    void remindersOnlyForOutstandingSeatsAndFeedbackRemainsScoped() {
        String id=run("ma","draft",draft("A","a1,a2",1));
        String other=run("mb","draft",draft("B","b1",1));
        run("dir","issue",ref(id));
        run("dir","issue",ref(other));
        assertNotEquals(entry("a1",id).title(),entry("b1",other).title());
        denied("CONFLICT",()->run("dir","issue",ref(id)));
        denied("CONFLICT",()->run("a1","report",ref(id).put("note","抢跑")));
        run("a1","receipt",ref(id));
        run("a1","report",ref(id).put("note","确认一号设备"));
        denied("CONFLICT",()->run("a1","report",ref(id).put("note","覆盖")));
        denied("CONFLICT",()->run("ma","accept",ref(id)));
        run("ma","remind",ref(id));
        assertTrue(entry("a1",id).detail().contains("催办 0 次"));
        assertTrue(entry("a2",id).detail().contains("催办 1 次"));
        assertFalse(entry("a2",id).detail().contains("一号设备"));
        assertFalse(entry("dir",id).detail().contains("一号设备"));
        assertTrue(entry("ma",id).detail().contains("一号设备"));
        run("a2","receipt",ref(id));
        run("a2","report",ref(id).put("note","已完成"));
        run("ma","accept",ref(id));
        assertEquals("DONE",entry("ma",id).state());
        denied("CONFLICT",()->run("ma","accept",ref(id)));
    }

    @Test
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    void parallelAcknowledgementsShareExactlyOneReceiptWithoutTouchingOtherRecipients() throws Exception {
        String id=run("ma","draft",draft("A","a1,a2",1));
        run("dir","issue",ref(id));
        var pool=Executors.newFixedThreadPool(6);
        var gate=new CountDownLatch(1);
        try {
            var results=IntStream.range(0,12).mapToObj(i->pool.submit(()->{
                gate.await();
                return run("a1","receipt",ref(id));
            })).toList();
            gate.countDown();
            for (var result : results) assertEquals(id,result.get(12,TimeUnit.SECONDS));
            assertEquals(1,db.queryForObject("""
                SELECT COUNT(*) FROM rec_delivery WHERE dispatch_id=? AND received_at IS NOT NULL
                """,Integer.class,id));
            assertTrue(entry("a2",id).actions().stream().anyMatch(a->a.code().equals("records.receipt")));
        } finally { pool.shutdownNow(); }
    }
}

