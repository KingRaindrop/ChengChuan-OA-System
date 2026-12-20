package com.group.oa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

// The race test commits from independent connections. Keep those commits out of other suites.
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:seal-workflow-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
@Transactional
class SealServiceTest {
    private static final String TEXT = " 试点用印\n采购用途限定。\n";
    @Autowired SealService service;
    @Autowired SealPermit permit;
    @Autowired SealRegistry registry;
    @Autowired SealJournal journal;
    @Autowired Directory directory;
    @Autowired FinanceService finance;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired Clock clock;

    private ObjectNode json() { return mapper.createObjectNode(); }
    private Actor who(String seat) { return directory.require(seat); }
    private SealService at(Instant instant) {
        return new SealService(db, directory, registry, permit, journal, Clock.fixed(instant, ZoneOffset.UTC));
    }
    private String run(String seat, String action, ObjectNode body) {
        return service.command(who(seat), "seal." + action, body).get("id");
    }
    private ObjectNode form(String seal, String mode) {
        ObjectNode body = json().put("sealId", seal).put("mode", mode).put("count", 1)
            .put("title", "合成演练 | 1:2").put("body", TEXT);
        if (mode.equals("LOAN")) body.put("dueAt", clock.instant().plusSeconds(7200).toString());
        return body;
    }
    private ObjectNode ref(String id) { return json().put("id", id); }
    private void decide(String seat, String id, String decision) {
        run(seat, "decide", ref(id).put("decision", decision));
    }
    private String ready(String mode) {
        String id = run("a1", "apply", form("A-DEPT", mode));
        decide("ma", id, "APPROVE");
        if ("LOAN".equals(mode)) decide("dir", id, "APPROVE");
        return id;
    }
    private List<SealService.SealRequest> requests(SealService svc, String seat) {
        List<?> rows = (List<?>) svc.view(who(seat)).get("requests");
        return rows.stream().map(SealService.SealRequest.class::cast).toList();
    }
    private SealService.SealRequest request(SealService svc, String seat, String id) {
        return requests(svc, seat).stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }
    private SealService.SealRequest request(String seat, String id) { return request(service, seat, id); }
    private Task task(String seat, String id) {
        return service.tasks(who(seat)).stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }
    private void hidden(String seat, String id) {
        assertTrue(requests(service, seat).stream().noneMatch(r -> r.id().equals(id)));
        assertTrue(service.tasks(who(seat)).stream().noneMatch(t -> t.id().equals(id)));
    }
    private void denied(String code, Runnable action) {
        assertEquals(code, assertThrows(ApiError.class, action::run).code());
    }

    @Test
    void officialNeedsTwoIndependentVotesAndOnlyTheDesignatedKeeperCanConsume() throws Exception {
        String id = run("a1", "apply", form("A-OFFICIAL", "ELECTRONIC"));
        assertEquals("SEAL", task("ma", id).kind());
        assertTrue(task("ma", id).canDecide());
        assertEquals(TEXT, request("ma", id).body());
        assertEquals(permit.digest(TEXT), request("ma", id).digest());
        for (String seat : List.of("b1", "b2", "mb", "dir", "a2")) hidden(seat, id);
        denied("FORBIDDEN", () -> decide("a1", id, "APPROVE"));
        denied("FORBIDDEN", () -> decide("dir", id, "APPROVE"));
        denied("FORBIDDEN", () -> decide("b1", id, "WITHDRAW"));
        decide("ma", id, "APPROVE");
        assertEquals("DIRECTOR", request("a1", id).route());
        assertFalse(task("ma", id).canDecide());
        assertTrue(task("dir", id).canDecide());
        denied("CONFLICT", () -> run("a2", "execute", ref(id)));
        decide("dir", id, "APPROVE");
        assertEquals("APPROVED", task("a1", id).status());
        assertTrue(request("a2", id).canExecute());
        String cipher = db.queryForObject("SELECT permit_cipher FROM seal_request WHERE id=?", String.class, id);
        assertNotNull(cipher);
        assertFalse(mapper.writeValueAsString(service.view(who("a2"))).contains(cipher));
        denied("FORBIDDEN", () -> run("ma", "execute", ref(id)));
        denied("INVALID_INPUT", () -> run("a2", "execute", ref(id).put("token", cipher)));
        run("a2", "execute", ref(id));
        assertEquals("ARCHIVED", request("a1", id).stage());
        assertNull(db.queryForObject("SELECT permit_cipher FROM seal_request WHERE id=?", String.class, id));
        denied("CONFLICT", () -> run("a2", "execute", ref(id)));
        denied("CONFLICT", () -> decide("a1", id, "WITHDRAW"));
    }

    @Test
    void inputPermissionsAndFinalRejectionAreEnforcedByServer() {
        denied("FORBIDDEN", () -> run("a2", "apply", form("A-DEPT", "ONSITE")));
        denied("FORBIDDEN", () -> run("ma", "apply", form("A-DEPT", "ONSITE")));
        denied("FORBIDDEN", () -> run("b1", "apply", form("A-DEPT", "ELECTRONIC")));
        denied("INVALID_INPUT", () -> run("a1", "apply", form("A-DEPT", "ELECTRONIC").put("count", 2)));
        denied("INVALID_INPUT", () -> run("a1", "apply", form("A-DEPT", "ELECTRONIC").put("digest", "x")));
        denied("INVALID_INPUT", () -> run("a1", "apply", form("A-DEPT", "ONSITE").put("body", "  ")));
        denied("INVALID_INPUT", () -> run("a1", "apply", form("A-DEPT", "LOAN")
            .put("dueAt", clock.instant().plus(Duration.ofDays(8)).toString())));
        denied("INVALID_INPUT", () -> run("a1", "apply", form("A-DEPT", "LOAN")
            .put("dueAt", clock.instant().minusSeconds(1).toString())));
        String id = run("b1", "apply", form("B-DEPT", "ONSITE"));
        hidden("a1", id);
        decide("mb", id, "REJECT");
        assertEquals("REJECTED", task("b1", id).status());
        denied("CONFLICT", () -> decide("mb", id, "APPROVE"));
        hidden("b2", id);
    }

    @Test
    void onSiteRejectsWrongOriginalAndSeparatesObservationFromAuthorization() {
        String id = ready("ONSITE");
        denied("SEAL_MISMATCH", () -> run("a2", "execute", ref(id)
            .put("beforeText", TEXT.trim()).put("afterText", TEXT).put("actualCount", 1)));
        assertEquals("READY", request("a1", id).stage());
        run("a2", "execute", ref(id).put("beforeText", TEXT).put("afterText", "").put("actualCount", 1));
        assertEquals("FLAGGED", request("a1", id).stage());
        denied("SEAL_CHANGED", () -> run("a2", "execute", ref(id)));
        assertEquals("SUSPENDED",registry.lock(who("ma"),"A-DEPT").state());
        denied("SEAL_CHANGED", () -> run("a1","apply",form("A-DEPT","ONSITE")));
        String proposal = run("ma","change",json().put("kind","ACTIVATE").put("sealId","A-DEPT"));
        run("dir","review",ref(proposal).put("decision","APPROVE"));
        String clean = ready("ONSITE");
        run("a2", "execute", ref(clean).put("beforeText", TEXT).put("afterText", TEXT).put("actualCount", 1));
        assertEquals("ARCHIVED", request("a1", clean).stage());
    }

    @Test
    void overdueLoanRemainsExclusiveUntilRecordedReturnAndFlagsOveruse() {
        String other = ready("ELECTRONIC");
        String id = ready("LOAN");
        run("a2", "execute", ref(id).put("beforeText", TEXT));
        assertTrue(registry.onLoan("A-DEPT"));
        assertFalse(request("a2", other).canExecute());
        denied("SEAL_BUSY", () -> run("a2", "execute", ref(other)));
        denied("SEAL_BUSY", () -> run("ma", "change", json().put("kind", "SUSPEND").put("sealId", "A-DEPT")));
        SealService overdue = at(Instant.parse(request("a1", id).dueAt()));
        assertTrue(request(overdue, "a1", id).overdue());
        assertTrue(request(overdue, "a2", id).canReturn());
        var observed = ref(id).put("afterText", TEXT).put("actualCount", 2);
        denied("FORBIDDEN", () -> run("a1", "return", observed));
        overdue.command(who("a2"), "seal.return", observed);
        assertFalse(registry.onLoan("A-DEPT"));
        assertEquals("FLAGGED", request("a1", id).stage());
        assertEquals(2,request("a2",id).comparison().actualCount());
        assertEquals("REVOKED",request("a1",other).stage());
        denied("SEAL_CHANGED", () -> run("a2", "execute", ref(other)));
        denied("SEAL_CHANGED", () -> run("a2", "return", observed));
    }

    @Test
    void deactivatedBorrowerCannotBlockKeeperFromReturningTheSeal() {
        String id = ready("LOAN");
        run("a2", "execute", ref(id).put("beforeText", TEXT));
        db.update("UPDATE oa_assignment SET active=FALSE WHERE id='a1'");
        assertTrue(request("a2", id).canReturn());
        run("a2", "return", ref(id).put("afterText", TEXT).put("actualCount", 1));
        assertFalse(registry.onLoan("A-DEPT"));
        assertEquals("ARCHIVED", request("ma", id).stage());
    }

    @Test
    void expireAtExactBoundAndWithdrawAfterVersionChange() {
        String id = ready("ELECTRONIC");
        Instant expires = Instant.parse(request("a1", id).expiresAt());
        SealService expired = at(expires);
        assertEquals("EXPIRED", request(expired, "a1", id).stage());
        denied("SEAL_EXPIRED", () -> expired.command(who("a2"), "seal.execute", ref(id)));
        expired.command(who("a1"), "seal.decide", ref(id).put("decision", "WITHDRAW"));
        assertEquals("WITHDRAWN", request("a1", id).stage());
        String changed = ready("ELECTRONIC");
        String proposal = run("ma", "change", json().put("kind", "SUSPEND").put("sealId", "A-DEPT"));
        run("dir", "review", ref(proposal).put("decision", "APPROVE"));
        assertEquals("REVOKED", request("a1", changed).stage());
        denied("SEAL_CHANGED", () -> run("a2", "execute", ref(changed)));
        decide("a1", changed, "WITHDRAW");
        assertFalse(request("a1", changed).canCancel());
    }

    @Test
    void detectsFrozenFormAndPermitSubstitution() {
        String one = ready("ELECTRONIC"), two = ready("ELECTRONIC");
        db.update("UPDATE seal_request SET title='替换' WHERE id=?", one);
        denied("SEAL_MISMATCH", () -> run("a2", "execute", ref(one)));
        db.update("UPDATE seal_request SET permit_cipher=(SELECT permit_cipher FROM seal_request WHERE id=?) WHERE id=?",
            one, two);
        denied("SEAL_TOKEN", () -> run("a2", "execute", ref(two)));
        assertEquals("EXPIRED", request("a1", two).stage());
        decide("a1", two, "WITHDRAW");
        String loan = ready("LOAN");
        db.update("UPDATE seal_request SET due_at=? WHERE id=?", clock.instant().plusSeconds(888), loan);
        denied("SEAL_MISMATCH", () -> run("a2", "execute", ref(loan).put("beforeText", TEXT)));
        assertFalse(registry.onLoan("A-DEPT"));
    }

    @Test
    void approvalNeverFollowsASeatToItsNewHolder() {
        String id = ready("ELECTRONIC");
        db.update("UPDATE oa_assignment SET person_id='p6' WHERE id='a2'");
        hidden("a2", id);
        denied("FORBIDDEN", () -> run("a2", "execute", ref(id)));
        assertEquals("REVOKED", request("a1", id).stage());
    }

    @Test
    void purchaseMustStayApprovedAndBelongToTheSameSeat() {
        Object result = finance.command(who("a1"), "finance.purchase",
            json().put("project", "STAMP001").put("title", "合成采购").put("amountCents", 2500));
        String pr = (String) ((Map<?, ?>) result).get("id");
        ObjectNode draft = form("A-DEPT", "ELECTRONIC").put("purchaseId", pr);
        denied("FORBIDDEN", () -> run("a1", "apply", draft));
        finance.command(who("ma"), "finance.decide", ref(pr).put("decision", "APPROVE"));
        denied("FORBIDDEN", () -> run("b1", "apply", form("B-DEPT", "ELECTRONIC").put("purchaseId", pr)));
        assertTrue(service.view(who("a1")).get("purchases").toString().contains(pr));
        assertFalse(service.view(who("b1")).get("purchases").toString().contains(pr));
        String id = run("a1", "apply", draft);
        decide("ma", id, "APPROVE");
        db.update("UPDATE fin_request SET status='WITHDRAWN' WHERE id=?", pr);
        assertEquals("REVOKED", request("a1", id).stage());
        denied("SEAL_POLICY", () -> run("a2", "execute", ref(id)));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void twoConcurrentExecutionsConsumeExactlyOnePermit() throws Exception {
        String id = ready("ELECTRONIC");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier gate = new CyclicBarrier(2);
        Callable<String> execute = () -> {
            gate.await(5, TimeUnit.SECONDS);
            try {
                run("a2", "execute", ref(id));
                return "APPLIED";
            } catch (ApiError e) { return e.code(); }
        };
        try {
            Future<String> first = pool.submit(execute);
            Future<String> second = pool.submit(execute);
            List<String> outcomes = new ArrayList<>(List.of(first.get(15, TimeUnit.SECONDS),
                second.get(15, TimeUnit.SECONDS)));
            Collections.sort(outcomes);
            assertEquals(List.of("APPLIED", "CONFLICT"), outcomes);
            assertEquals("ARCHIVED", request("a1", id).stage());
            assertNull(db.queryForObject("SELECT permit_cipher FROM seal_request WHERE id=?", String.class, id));
        } finally {
            pool.shutdownNow();
        }
    }
}
