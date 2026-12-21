package com.group.oa;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class FinanceServiceTest {
    @Autowired FinanceService finance;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    @Autowired WorkspaceService workspace;

    private ObjectNode body() { return JsonNodeFactory.instance.objectNode(); }
    private Actor seat(String seat) { return directory.require(seat); }
    private String create(String seat, String action, String title, int cents, String ref) {
        Object result = finance.command(seat(seat), "finance." + action, body()
            .put("title", title).put("amountCents", cents)
            .put("expense".equals(action) ? "invoiceNo" : "project", ref));
        return (String) ((Map<?, ?>) result).get("id");
    }
    private void decide(String seat, String id, String outcome) {
        finance.command(seat(seat), "finance.decide", body().put("id", id).put("decision", outcome));
    }
    private long amount(String seat, String field) {
        return ((Number) finance.view(seat(seat)).get(field + "Cents")).longValue();
    }
    private Task task(String seat, String id) {
        return finance.tasks(seat(seat)).stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }
    private void denied(String expected, Runnable work) {
        assertEquals(expected, assertThrows(ApiError.class, work::run).code());
    }

    @Test
    void missingBudgetDoesNotBreakTheWorkspaceOrAllowUnfundedRequests() {
        db.update("DELETE FROM fin_budget WHERE dept_id='B'");
        String token = (String) workspace.session("", "b2", true, "missing-budget").get("token");
        var home = workspace.view(token);
        assertNotNull(home.get("time"));
        var budget = (Map<?, ?>) home.get("finance");
        assertEquals(false, budget.get("budgetConfigured"));
        assertEquals(false, budget.get("canSubmit"));
        for (String field : new String[] {"limit", "held", "used", "available"}) {
            assertEquals(0L, budget.get(field + "Cents"));
        }
        assertEquals(true, finance.view(seat("a2")).get("budgetConfigured"));
        denied("BUDGET_EXCEEDED", () -> create("b2", "expense", "无预算", 100, "UNFUNDED01"));
        denied("BUDGET_EXCEEDED", () -> create("b2", "purchase", "无预算", 100, "UNFUNDED02"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fin_invoice WHERE invoice_key='UNFUNDED01'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fin_request WHERE dept_id='B'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fin_budget WHERE dept_id='B'", Integer.class));
    }

    @Test
    void seededManagerHasTwoDifferentRequestsAndOneDepartmentLedger() {
        var pending = finance.tasks(seat("ma")).stream().filter(Task::canDecide).toList();
        assertEquals(2, pending.size());
        assertEquals(2L, pending.stream().map(Task::kind).distinct().count());
        assertEquals(396_650L, amount("a1", "held"));
        assertEquals(amount("a2", "available"), amount("ma", "available"));
        assertEquals(0L, amount("mb", "held"));
    }

    @Test
    void usesHoldExactlyOnceProtectsInvoiceAndKeepsOtherSeatsOut() {
        long available = amount("ma", "available");
        long held = amount("ma", "held");
        String id = create("a1", "expense", "办公费用", 1599, "AB-123-456");
        assertEquals(available - 1599, amount("a2", "available"));
        assertTrue(finance.tasks(seat("b1")).stream().noneMatch(t -> t.id().equals(id)));
        assertFalse(((Map<?, ?>) finance.view(seat("mb")).get("details")).containsKey(id));
        denied("INVOICE_TAKEN", () -> create("b1", "expense", "换岗重报", 5, "ａｂ１２３４５６"));
        denied("FORBIDDEN", () -> decide("b1", id, "WITHDRAW"));
        denied("FORBIDDEN", () -> decide("mb", id, "APPROVE"));
        decide("ma", id, "APPROVE");
        assertEquals(held, amount("ma", "held"));
        assertEquals(1599, amount("ma", "used"));
        assertEquals(available - 1599, amount("ma", "available"));
        denied("NOT_PENDING", () -> decide("ma", id, "APPROVE"));
        denied("INVOICE_TAKEN", () -> create("b2", "expense", "其他人重报", 1599, "aB 123456"));
    }

    @Test
    void rejectionAndWithdrawalReleaseBudgetAndInvoice() {
        long start = amount("a2", "available");
        String id = create("a2", "expense", "办公费用", 9200, "INV10007");
        decide("ma", id, "REJECT");
        assertEquals(start, amount("ma", "available"));
        String next = create("a1", "expense", "修订后", 8900, "INV-10007");
        decide("a1", next, "WITHDRAW");
        assertEquals(start, amount("a2", "available"));
        assertEquals("FIN_RELEASED", task("a1", next).progress());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fin_invoice WHERE invoice_key='INV10007'", Integer.class));
    }

    @Test
    void managerCannotApproveOwnDemandAndPurchaseDoesNotPretendReceipt() {
        long held = amount("ma", "held");
        String id = create("ma", "purchase", "测试工具", 3400, "RND42");
        assertEquals("FIN_DIRECTOR", task("ma", id).progress());
        assertTrue(task("dir", id).canDecide());
        denied("FORBIDDEN", () -> decide("ma", id, "APPROVE"));
        decide("dir", id, "APPROVE");
        assertEquals("FIN_COMMITTED", task("ma", id).progress());
        assertEquals(held + 3400, amount("ma", "held"));
        assertEquals(0L, amount("ma", "used"));
        denied("NO_APPROVER", () -> create("dir", "purchase", "无上级", 10, "UPPER01"));
    }

    @Test
    void concurrentRiskScopeMovesBothUnsignedRequestsOutOfLowerTier() {
        String first = create("a1", "purchase", "内网设备", 600_000, "W-007");
        assertTrue(task("ma", first).canDecide());
        String next = create("b2", "purchase", "第二期配件", 400_000, "w007");
        assertEquals("FIN_CONTROL", task("a1", first).progress());
        assertEquals("FIN_CONTROL", task("b2", next).progress());
        denied("FORBIDDEN", () -> decide("ma", first, "APPROVE"));
        denied("FORBIDDEN", () -> decide("dir", next, "APPROVE"));
        String large = create("b2", "purchase", "第三期", 9_000_000, "W007");
        assertEquals("FIN_COMMITTEE", task("b2", large).progress());
        assertEquals("FIN_COMMITTEE", task("a1", first).progress());
        decide("a1", first, "WITHDRAW");
        decide("b2", next, "WITHDRAW");
        decide("b2", large, "WITHDRAW");
        assertEquals(0L, amount("mb", "held"));
    }

    @Test
    void changedSeatAndProjectCannotResetSameDayPersonAggregation() {
        String first = create("a1", "purchase", "工作台桌面", 650_000, "ALPHA");
        decide("ma", first, "APPROVE");
        String other = create("b1", "purchase", "单独采购支架", 360_000, "BETA");
        assertEquals("FIN_CONTROL", task("b1", other).progress());
        assertEquals("FIN_COMMITTED", task("a1", first).progress());
    }

    @Test
    void loweringApprovalLimitRechecksTheCombinedPurchaseAmountBeforeDecision() {
        String first = create("a1", "purchase", "会议终端", 170_000, "RND-39");
        String second = create("a1", "purchase", "会议支架", 130_000, "rnd39");
        assertTrue(task("ma", first).canDecide());
        assertTrue(task("ma", second).canDecide());
        long held = amount("a1", "held");
        db.update("UPDATE fin_authority SET purchase_cap=200000 WHERE seat_id='ma'");
        assertEquals("FIN_BLOCKED", task("a1", first).progress());
        assertEquals("FIN_BLOCKED", task("a1", second).progress());
        assertFalse(((Map<?, ?>) finance.view(seat("ma")).get("details")).containsKey(first));
        denied("FORBIDDEN", () -> decide("ma", second, "APPROVE"));
        assertEquals(held, amount("a1", "held"));
        db.update("UPDATE fin_authority SET purchase_cap=300000 WHERE seat_id='ma'");
        decide("ma", first, "APPROVE");
        // An approved purchase still counts towards the reviewer's obligation.
        db.update("UPDATE fin_authority SET purchase_cap=200000 WHERE seat_id='ma'");
        denied("FORBIDDEN", () -> decide("ma", second, "APPROVE"));
        decide("a1", second, "WITHDRAW");
        assertEquals(held - 130_000, amount("a1", "held"));
    }

    @Test
    void revocationDisablesReviewerAndBlocksDetails() {
        String id = create("a1", "purchase", "调研设备", 4700, "REV01");
        db.update("DELETE FROM fin_authority WHERE seat_id='ma'");
        assertFalse(((Map<?, ?>) finance.view(seat("ma")).get("details")).containsKey(id));
        assertEquals("FIN_BLOCKED", task("a1", id).progress());
        denied("FORBIDDEN", () -> decide("ma", id, "APPROVE"));
        decide("a1", id, "WITHDRAW");
    }

    @Test
    void invalidNumbersAndInsufficientSharedBudgetDoNotCreateHolds() {
        long before = amount("ma", "available");
        denied("BUDGET_EXCEEDED", () -> create("a1", "purchase", "余额不足", 50_000_000, "OVER"));
        denied("INVALID_INPUT", () -> create("a1", "expense", "负数", -1, "NEG1000"));
        assertEquals(before, amount("a2", "available"));
    }
}
