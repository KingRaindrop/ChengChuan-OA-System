package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CollabServiceTest {
    @Autowired CollabService service;
    @Autowired Directory directory;
    @Autowired JdbcTemplate db;
    private final ObjectMapper json = new ObjectMapper();

    private String act(String seat, String action, Map<String,?> body) {
        Object result = service.command(directory.require(seat), "collab." + action, json.valueToTree(body));
        return json.valueToTree(result).path("id").asText();
    }

    private JsonNode view(String seat) {
        return json.valueToTree(service.view(directory.require(seat)));
    }

    private JsonNode row(String seat, String list, String id) {
        return StreamSupport.stream(view(seat).path(list).spliterator(), false)
            .filter(item -> (item.has("message") ? item.path("message") : item).path("id").asText().equals(id))
            .findFirst().orElse(null);
    }

    @Test
    void checkingEveryAddressBeforePersistPreventsPartialOrHiddenDelivery() {
        for (String key : List.of("cc", "bcc")) {
            assertThrows(ApiError.class, () -> act("ma", "send", Map.of("channel","MAIL",
                "to",List.of("a1"),key,List.of("b2"),"subject","forbidden","contents","blocked")));
        }
        assertThrows(ApiError.class, () -> act("ma", "send", Map.of("channel","MAIL",
            "to",List.of("a1"),"cc",List.of("dir"),"subject","forbidden","contents","blocked")));
        assertThrows(ApiError.class, () -> act("a1", "send", Map.of("channel","IM",
            "to",List.of("dir"),"contents","blocked")));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM collab_message WHERE contents='blocked'", Integer.class));
    }

    @Test
    void bccIsPrivateAndReadReceiptIsBoundToCurrentAssignment() {
        String id = act("ma","send", Map.of("channel","MAIL","to",List.of("a1"),
            "bcc",List.of("a2"),"subject","Guide","contents","Please confirm"));
        assertEquals("a2",row("ma","messages",id).path("bcc").get(0).asText());
        assertTrue(row("a1","messages",id).path("bcc").isEmpty());
        assertTrue(row("a2","messages",id).path("message").path("unread").asBoolean());
        assertNull(row("b1","messages",id));
        assertThrows(ApiError.class, () -> act("b1","read",Map.of("id",id)));
        act("a1","read",Map.of("id",id));
        assertFalse(row("a1","messages",id).path("message").path("unread").asBoolean());
        assertTrue(row("a2","messages",id).path("message").path("unread").asBoolean());
    }

    @Test
    void attachmentsAndPreviewsCannotCrossSeatsOrOverrideClassification() {
        act("a1","preview",Map.of("id","guide-ma"));
        assertTrue(view("a1").path("preview").path("watermark").asText().contains("a1"));
        assertFalse(view("b1").has("preview"));
        assertThrows(ApiError.class, () -> act("b1","preview",Map.of("id","guide-ma")));
        assertThrows(ApiError.class, () -> act("a1","preview",Map.of("id","review-ma")));
        assertThrows(ApiError.class, () -> act("ma","send", Map.of("channel","IM","to",List.of("dir"),
            "contents","file","documentId","guide-ma")));
        assertThrows(ApiError.class, () -> act("ma","send", Map.of("channel","IM","to",List.of("a1"),
            "contents","file","documentId","review-ma")));
        String id = act("ma","send", Map.of("channel","IM","to",List.of("a1"),
            "contents","file","documentId","guide-ma"));
        assertEquals("guide-ma",row("a1","messages",id).path("message").path("documentId").asText());
    }

    @Test
    void forwardsAreImmutableAndNeverExtendOriginalAudience() {
        String origin = act("a1","send", Map.of("channel","MAIL","to",List.of("ma","a2"),
            "subject","handoff","contents","original"));
        assertThrows(ApiError.class, () -> act("ma","send", Map.of("channel","MAIL",
            "to",List.of("dir"),"sourceId",origin)));
        assertThrows(ApiError.class, () -> act("ma","send", Map.of("channel","MAIL",
            "to",List.of("a2"),"sourceId",origin,"contents","rewrite")));
        String forwarded = act("ma","send",Map.of("channel","MAIL","to",List.of("a2"),"sourceId",origin));
        assertEquals("original",row("a2","messages",forwarded).path("message").path("contents").asText());
        db.update("UPDATE oa_assignment SET active=FALSE WHERE id='a1'");
        assertNull(row("a2","messages",forwarded));
    }

    @Test
    void localServiceRoutesAggregateReportsButKeepIndependentReceipts() {
        var payload = Map.of("site","SH-B08","category","AC");
        assertThrows(ApiError.class, () -> act("a1","ticket",Map.of("site","SH-B08","category","AC","to","dir")));
        String id = act("a1","ticket",payload);
        assertEquals(id,act("a1","ticket",payload));
        String other = act("b2","ticket",payload);
        String incident = row("a1","tickets",id).path("incidentId").asText();
        assertNotEquals(id,other);
        assertEquals(incident,row("b2","tickets",other).path("incidentId").asText());
        assertEquals(2,row("ma","incidents",incident).path("reports").asInt());
        assertNull(row("mb","incidents",incident));
        assertNull(row("b1","tickets",id));
        String remote = act("a2","ticket",Map.of("site","SH-A03","category","AC"));
        assertNotEquals(incident,row("a2","tickets",remote).path("incidentId").asText());
        assertThrows(ApiError.class, () -> act("mb","progress",Map.of("id",incident,"state","PROCESSING")));
        assertThrows(ApiError.class, () -> act("ma","progress",Map.of("id",incident,"state","RESOLVED")));
        act("ma","progress",Map.of("id",incident,"state","PROCESSING"));
        act("ma","progress",Map.of("id",incident,"state","RESOLVED"));
        assertThrows(ApiError.class, () -> act("b1","confirm", Map.of("id",id)));
        act("a1","confirm", Map.of("id",id));
        assertEquals("CLOSED",row("a1","tickets",id).path("state").asText());
        assertEquals("RESOLVED",row("b2","tickets",other).path("state").asText());
        String network = act("dir","ticket",Map.of("site","SH-A03","category","VPN"));
        String vpn = row("dir","tickets",network).path("incidentId").asText();
        assertNotNull(row("mb","incidents",vpn));
        assertNull(row("ma","incidents",vpn));
    }
}
