package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Use committed HTTP transactions. Only the audit/outbox assertions access the database. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:api_http_cases;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class ApiIntegrationTest {
    private static final String BASE = "/api/v1";
    private static final String HOST = "127.0.0.1:8080";
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    private String key() { return UUID.randomUUID().toString(); }

    private JsonNode request(MockHttpServletRequestBuilder builder, String token, int expected) throws Exception {
        builder.header("Host", HOST).header("Origin", "http://" + HOST).accept(MediaType.APPLICATION_JSON);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var response = http.perform(builder)
            .andExpect(status().is(expected))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn().getResponse();
        JsonNode result = json.readTree(response.getContentAsByteArray());
        assertNotNull(response.getHeader("X-Request-Id"));
        if (result.has("requestId")) assertEquals(response.getHeader("X-Request-Id"), result.path("requestId").asText());
        return result;
    }

    private MockHttpServletRequestBuilder write(String path, Map<String,?> body) throws Exception {
        return post(BASE + path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
    }

    private String login(String seat) throws Exception {
        var result = request(write("/demo/session", Map.of("assignmentId", seat)), null, 200);
        assertFalse(result.path("token").asText().isBlank());
        assertTrue(result.hasNonNull("expiresAt"));
        return result.path("token").asText();
    }

    private JsonNode workspace(String token) throws Exception {
        return request(get(BASE + "/workspace"), token, 200);
    }

    private JsonNode act(String token, String action, String key, Map<String,?> body, int code) throws Exception {
        var builder = write("/actions/" + action, body);
        if (key != null) builder.header("Idempotency-Key", key);
        JsonNode result = request(builder, token, code);
        if (code == 200) assertTrue(result.path("ok").asBoolean());
        else assertFalse(result.has("result"));
        return result;
    }

    private JsonNode task(JsonNode workspace, String id) {
        for (JsonNode task : workspace.path("tasks")) {
            if (id.equals(task.path("id").asText())) return task;
        }
        return null;
    }

    private void event(JsonNode result, String seat, String action, String outcome, String objectId, boolean published) {
        String requestId = result.path("requestId").asText();
        assertFalse(requestId.isBlank());
        var records = db.queryForList("""
            SELECT a.assignment_id, a.event_type, a.outcome, a.object_id, o.id AS outbox_id
            FROM oa_audit a LEFT JOIN oa_outbox o ON a.event_id=o.id WHERE a.request_id=?
            """, requestId);
        assertEquals(1, records.size());
        var record = records.get(0);
        assertEquals(seat, record.get("assignment_id"));
        assertEquals(action, record.get("event_type"));
        assertEquals(outcome, record.get("outcome"));
        assertEquals(objectId, record.get("object_id"));
        assertEquals(published, record.get("outbox_id") != null);
    }

    @Test
    void localBoundaryRejectsUntrustedRequestsBeforeLogin() throws Exception {
        http.perform(get(BASE + "/workspace").header("Host", "external.invalid"))
            .andExpect(status().isForbidden());
        http.perform(write("/demo/session", Map.of("assignmentId", "ma"))
            .header("Host", HOST).header("Origin", "https://external.invalid"))
            .andExpect(status().isForbidden());
        assertEquals("SESSION_EXPIRED", request(get(BASE + "/workspace"), null, 401).path("code").asText());
    }

    @Test
    void onlySamePersonCanSwitchAndThePreviousTokenIsRevoked() throws Exception {
        String first = login("a1");
        var a = workspace(first);
        assertEquals("a1", a.at("/actor/assignmentId").asText());
        assertEquals(2, a.path("seats").size());
        for (JsonNode seat : a.path("seats")) assertEquals("p1", seat.path("personId").asText());
        assertTrue(a.at("/time/availableMinutes").isNumber());
        assertTrue(a.at("/finance/availableCents").isNumber());
        assertTrue(a.at("/collab/unread").isNumber());
        assertTrue(a.path("tasks").isArray());
        assertTrue(a.at("/collab/documents").toString().contains("guide-ma"));

        var denied = request(write("/session/switch", Map.of("assignmentId", "ma")), first, 403);
        assertEquals("FORBIDDEN", denied.path("code").asText());
        event(denied, "a1", "seat.switch", "FORBIDDEN", null, false);
        var changed = request(write("/session/switch", Map.of("assignmentId", "b1")), first, 200);
        event(changed, "b1", "seat.switch", "OK", "b1", false);
        String second = changed.path("token").asText();
        assertNotEquals(first, second);
        assertEquals("SESSION_EXPIRED", request(get(BASE + "/workspace"), first, 401).path("code").asText());
        var stale = act(first, "collab.preview", key(), Map.of("id", "guide-ma"), 401);
        assertEquals("SESSION_EXPIRED", stale.path("code").asText());
        var b = workspace(second);
        assertEquals("b1", b.at("/actor/assignmentId").asText());
        assertEquals(a.at("/actor/personId"), b.at("/actor/personId"));
        assertFalse(b.at("/collab/documents").toString().contains("guide-ma"));
        assertTrue(b.at("/collab/documents").toString().contains("guide-mb"));
    }

    @Test
    void replayReturnsTheOriginalExpenseWithoutASecondReservationOrOutboxEvent() throws Exception {
        String employee = login("b2"), manager = login("mb"), other = login("ma");
        String retry = key();
        var original = workspace(employee).path("finance");
        String number = "HTTP" + key().replace("-", "");
        var body = Map.of("title", "服务台耗材", "invoiceNo", number, "amountCents", 1788);
        var noKey = act(employee, "finance.expense", null, body, 400);
        assertEquals("KEY_REQUIRED", noKey.path("code").asText());
        var first = act(employee, "finance.expense", retry, body, 200);
        String id = first.at("/result/id").asText();
        assertFalse(id.isBlank());
        assertFalse(first.path("replayed").asBoolean());
        event(first, "b2", "finance.expense", "OK", id, true);

        var replay = act(employee, "finance.expense", retry, body, 200);
        assertTrue(replay.path("replayed").asBoolean());
        assertEquals(first.path("result"), replay.path("result"));
        assertNotEquals(first.path("requestId"), replay.path("requestId"));
        event(replay, "b2", "finance.expense", "REPLAY", null, false);
        var conflict = act(employee, "finance.expense", retry,
            Map.of("title", "服务台耗材", "invoiceNo", number, "amountCents", 1789), 409);
        assertEquals("KEY_CONFLICT", conflict.path("code").asText());
        event(conflict, "b2", "finance.expense", "KEY_CONFLICT", null, false);
        var held = workspace(employee).path("finance");
        assertEquals(original.path("heldCents").asLong() + 1788, held.path("heldCents").asLong());
        assertEquals(original.path("availableCents").asLong() - 1788, held.path("availableCents").asLong());

        var approval = Map.of("id", id, "decision", "APPROVE");
        var foreign = workspace(other);
        assertNull(task(foreign, id));
        assertFalse(foreign.at("/finance/details").has(id));
        var denied = act(other, "finance.decide", key(), approval, 403);
        event(denied, "ma", "finance.decide", "FORBIDDEN", null, false);
        assertTrue(task(workspace(manager), id).path("canDecide").asBoolean());
        var approved = act(manager, "finance.decide", key(), approval, 200);
        event(approved, "mb", "finance.decide", "OK", id, true);
        var after = workspace(employee);
        assertEquals("APPROVED", task(after, id).path("status").asText());
        assertEquals(original.path("heldCents").asLong(), after.at("/finance/heldCents").asLong());
        assertEquals(original.path("usedCents").asLong() + 1788, after.at("/finance/usedCents").asLong());
    }

    @Test
    void bothManagersMustApproveAndTheSharedLeaveBalanceIsChargedOnce() throws Exception {
        String a = login("a1"), b = login("b1"), ma = login("ma"), mb = login("mb"), director = login("dir");
        var before = workspace(a).path("time");
        String date = LocalDate.parse(before.path("businessDate").asText()).plusDays(8).toString();
        var created = act(a, "time.apply", key(), Map.of("date", date, "period", "FULL"), 200);
        String id = created.at("/result/id").asText();
        event(created, "a1", "time.apply", "OK", id, true);
        assertEquals(before.path("heldMinutes").asInt() + 480, workspace(b).at("/time/heldMinutes").asInt());
        assertEquals("0/2", task(workspace(ma), id).path("progress").asText());
        assertNull(task(workspace(director), id));
        var approve = Map.of("id", id, "decision", "APPROVE");
        var denied = act(director, "time.decide", key(), approve, 403);
        assertEquals("FORBIDDEN", denied.path("code").asText());
        event(denied, "dir", "time.decide", "FORBIDDEN", null, false);

        var first = act(ma, "time.decide", key(), approve, 200);
        event(first, "ma", "time.decide", "OK", id, true);
        var pending = workspace(b);
        assertEquals("PENDING", task(pending, id).path("status").asText());
        assertEquals("1/2", task(pending, id).path("progress").asText());
        assertEquals(before.path("usedMinutes"), pending.at("/time/usedMinutes"));
        assertFalse(task(workspace(ma), id).path("canDecide").asBoolean());
        assertTrue(task(workspace(mb), id).path("canDecide").asBoolean());

        var second = act(mb, "time.decide", key(), approve, 200);
        event(second, "mb", "time.decide", "OK", id, true);
        var duplicate = act(mb, "time.decide", key(), approve, 409);
        assertEquals("TIME_CLOSED", duplicate.path("code").asText());
        event(duplicate, "mb", "time.decide", "TIME_CLOSED", null, false);
        for (String seat : List.of(a, b)) {
            var after = workspace(seat);
            assertEquals("APPROVED", task(after, id).path("status").asText());
            assertEquals("2/2", task(after, id).path("progress").asText());
            assertEquals(before.path("heldMinutes"), after.at("/time/heldMinutes"));
            assertEquals(before.path("usedMinutes").asInt() + 480, after.at("/time/usedMinutes").asInt());
            assertEquals(before.path("availableMinutes").asInt() - 480, after.at("/time/availableMinutes").asInt());
        }
    }

    @Test
    void forbiddenCopyAndCrossDepartmentReferenceProduceNoPartialDelivery() throws Exception {
        String sender = login("a1"), manager = login("ma"), director = login("dir");
        String marker = key();
        var mail = act(sender, "collab.send", key(), Map.of("channel","MAIL","subject","test",
            "contents",marker,"to",List.of("ma"),"cc",List.of("dir")), 403);
        assertEquals("COMM_DENIED", mail.path("code").asText());
        event(mail, "a1", "collab.send", "COMM_DENIED", null, false);
        var attachment = act(manager, "collab.send", key(), Map.of("channel","IM","to",List.of("dir"),
            "contents",marker,"documentId","guide-ma"), 403);
        assertEquals("DOC_DENIED", attachment.path("code").asText());
        event(attachment, "ma", "collab.send", "DOC_DENIED", null, false);
        for (String token : List.of(sender, manager, director))
            assertFalse(workspace(token).at("/collab/messages").toString().contains(marker));
    }
}
