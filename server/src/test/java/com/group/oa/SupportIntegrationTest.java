package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:diagnostics;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000")
@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class SupportIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired ApiController api;
    @Autowired PilotData seed;
    private static final String API="/api/v1/";
    private static final String SECRET="private-business-body";

    private String id() { return UUID.randomUUID().toString(); }

    private JsonNode call(MockHttpServletRequestBuilder request,String token,int statusCode) throws Exception {
        request.header("Host","127.0.0.1:8080").accept("application/json");
        if (token!=null) request.header("Authorization","Bearer "+token);
        var response=http.perform(request).andExpect(status().is(statusCode))
            .andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse();
        JsonNode value=json.readTree(response.getContentAsByteArray());
        assertNotNull(response.getHeader("X-Request-Id"));
        if (value.has("requestId")) assertEquals(response.getHeader("X-Request-Id"),value.path("requestId").asText());
        if (statusCode>=400) assertEquals(2,value.size());
        assertFalse(value.toString().contains(SECRET));
        return value;
    }

    private String login(String seat) throws Exception {
        return call(post(API+"demo/session").contentType("application/json")
            .content(json.writeValueAsBytes(Map.of("assignmentId",seat))),null,200).get("token").asText();
    }

    private JsonNode run(String token,String action,Map<String,?> body,String key,int expected) throws Exception {
        return call(post(API+"actions/"+action).contentType("application/json")
            .header("Idempotency-Key",key).content(json.writeValueAsBytes(body)),token,expected);
    }

    private JsonNode monitor(String token,int expected) throws Exception {
        return call(get(API+"support/monitor"),token,expected);
    }

    private String denied(String token) throws Exception {
        return run(token,"collab.preview",Map.of("id",SECRET),id(),403).path("requestId").asText();
    }

    private String ticket(String token,String rid) throws Exception {
        return run(token,"collab.report",Map.of("requestId",rid),id(),200).at("/result/id").asText();
    }

    private String incident(String ticket) {
        return db.queryForObject("SELECT incident_id FROM collab_ticket WHERE id=?",String.class,ticket);
    }

    private JsonNode group(JsonNode view,String code) {
        for(var group:view.path("groups")) if (code.equals(group.path("code").asText())) return group;
        throw new AssertionError("Missing group "+code);
    }

    @Test void scopedReportSurvivesRollbackAndConcurrentReplayWithoutLeakingDraft() throws Exception {
        String a=login("a1"),b=login("b1"),other=login("a2"),it=login("mb");
        String rid=denied(a);
        var body=Map.of("requestId",rid);
        assertEquals("DOC_DENIED",db.queryForObject("SELECT outcome FROM oa_audit WHERE request_id=?",String.class,rid));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM collab_preview WHERE document_id=?",Integer.class,SECRET));
        for (String seat:List.of(b,other,it))
            assertEquals("REPORT_UNAVAILABLE",run(seat,"collab.report",body,id(),403).get("code").asText());
        run(a,"collab.report",Map.of("requestId",rid,"message",SECRET),id(),400);
        run(a,"collab.report",Map.of("requestId",rid,"code","NETWORK_ERROR"),id(),400);
        run(a,"collab.report",Map.of("requestId",id()),id(),403);
        run(a,"collab.ticket",Map.of("site","OA-SERVICE","category","DIAGNOSTIC"),id(),403);
        assertFalse(call(get(API+"workspace"),a,200).at("/collab/routes").toString().contains("DIAGNOSTIC"));
        var pool=Executors.newFixedThreadPool(4);
        var ids=new HashSet<String>();
        try {
            List<Callable<String>> work=Collections.nCopies(4,()->ticket(a,rid));
            for(var result:pool.invokeAll(work)) ids.add(result.get(10,TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
        assertEquals(1,ids.size());
        String sr=ids.iterator().next(),key=id();
        var first=run(a,"collab.report",body,key,200);
        assertEquals(sr,first.at("/result/id").asText());
        assertTrue(run(a,"collab.report",body,key,200).path("replayed").asBoolean());
        assertEquals(sr,db.queryForObject("SELECT object_id FROM oa_audit WHERE request_id=? AND event_type='collab.report'",
            String.class,first.get("requestId").asText()));
        assertEquals(sr,db.queryForObject("SELECT ticket_id FROM oa_diagnostic WHERE request_id=?",String.class,rid));
        for(int i=0;i<4;i++) denied(other);
        String second=ticket(other,denied(other));
        assertNotEquals(sr,second);
        assertEquals(incident(sr),incident(second));
        var view=monitor(it,200);
        assertTrue(group(view,"DOC_DENIED").path("alert").asBoolean());
        assertTrue(view.path("reports").toString().contains(rid));
        assertTrue(view.path("reports").toString().contains(incident(sr)));
        for(var field:List.of("personId","assignmentId","owner_scope","empNo","SH01351","stack","message",sr))
            assertFalse(view.toString().contains(field));
        assertTrue(db.queryForObject("SELECT count(*) FROM oa_audit WHERE event_type='support.monitor' AND outcome='OK'",
            Integer.class)>0);
        monitor(null,401);
        for(var name:List.of("a1","b1","ma","dir","hr","legal","finance","aud")) monitor(login(name),403);
    }

    @Test void movedSeatCannotListConfirmOrReuseItsFormerSupportReceipt() throws Exception {
        String original=login("a2"),rid=denied(original),sr=ticket(original,rid);
        db.update("UPDATE oa_assignment SET dept_id='B',manager_id='mb' WHERE id='a2'");
        try {
            call(get(API+"support/mine"),original,401);
            String moved=login("a2");
            assertFalse(call(get(API+"workspace"),moved,200).at("/collab/tickets").toString().contains(sr));
            assertFalse(call(get(API+"support/mine"),moved,200).toString().contains(sr));
            run(moved,"collab.confirm",Map.of("id",sr),id(),403);
            run(moved,"collab.report",Map.of("requestId",rid),id(),403);
            assertNotEquals(sr,ticket(moved,denied(moved)));
        } finally { db.update("UPDATE oa_assignment SET dept_id='A',manager_id='ma' WHERE id='a2'"); }
    }

    @Test void clientReportsAreRestrictedThrottledAndSeparateFromServerFaults() throws Exception {
        String user=login("b2");
        for (String code:List.of("INTERNAL_ERROR","SEAL_AUDIT",SECRET))
            run(user,"collab.report",Map.of("requestId","LOCAL-"+id(),"code",code),id(),400);
        run(user,"collab.report",Map.of("requestId","LOCAL-"+id(),"code","NETWORK_ERROR","status",500),id(),400);
        var body=Map.of("requestId","LOCAL-"+id(),"code","NETWORK_ERROR");
        String sr=run(user,"collab.report",body,id(),200).at("/result/id").asText();
        for(int i=0;i<4;i++) assertEquals(sr,run(user,"collab.report",
            Map.of("requestId","LOCAL-"+id(),"code","NETWORK_ERROR"),id(),200).at("/result/id").asText());
        run(user,"collab.report",Map.of("requestId","LOCAL-"+id(),"code","NETWORK_ERROR"),id(),429);
        assertEquals(sr,run(user,"collab.report",body,id(),200).at("/result/id").asText());
        run(login("ma"),"collab.report",body,id(),403);
        var group=group(monitor(login("mb"),200),"NETWORK_ERROR");
        assertEquals(0,group.path("status").asInt(-1));
        assertTrue(group.path("alert").asBoolean());
        assertEquals("CLIENT",group.path("area").asText());
    }

    @Test void restrictedSeatsCanOnlyConfirmTheirOwnDiagnosticReceipt() throws Exception {
        String user=login("aud"),it=login("mb");
        String rid=run(user,"time.punch",Map.of(),id(),403).get("requestId").asText();
        String sr=ticket(user,rid);
        String inc=incident(sr);
        assertFalse(call(get(API+"workspace"),user,200).has("collab"));
        var mine=call(get(API+"support/mine"),user,200);
        assertEquals(sr,mine.at("/tickets/0/id").asText());
        var body=Map.of("id",sr);
        run(user,"support.confirm",body,id(),409);
        run(user,"collab.confirm",body,id(),403);
        run(login("ma"),"collab.progress",Map.of("id",inc,"state","PROCESSING"),id(),403);
        for (String state:List.of("PROCESSING","RESOLVED"))
            run(it,"collab.progress",Map.of("id",inc,"state",state),id(),200);
        run(login("hr"),"support.confirm",body,id(),403);
        run(user,"support.confirm",body,id(),200);
        assertEquals("CLOSED",call(get(API+"support/mine"),user,200).at("/tickets/0/state").asText());
    }

    @Test void expiredReferencesAndRevokedDutyFailClosedEvenAfterReseeding() throws Exception {
        String user=login("ma"),it=login("mb");
        String old=denied(user),fresh=denied(user);
        db.update("UPDATE oa_diagnostic SET created_at=? WHERE request_id=?",Instant.now().minusSeconds(90000),old);
        run(user,"collab.report",Map.of("requestId",old),id(),403);
        db.update("UPDATE oa_support_duty SET dept_id='A' WHERE assignment_id='mb'");
        try {
            seed.run(null);
            assertFalse(call(get(API+"workspace"),it,200).at("/collab/canMonitor").asBoolean());
            monitor(it,403);
            run(user,"collab.report",Map.of("requestId",fresh),id(),503);
            assertNull(db.queryForObject("SELECT ticket_id FROM oa_diagnostic WHERE request_id=?",String.class,fresh));
        } finally { db.update("UPDATE oa_support_duty SET dept_id='B' WHERE assignment_id='mb'"); }
        assertTrue(ticket(user,fresh).startsWith("SR-"));
    }

    @Test void unexpectedFailuresAreSanitizedDeduplicatedAndAlerted() throws Exception {
        String user=login("dir");
        for (Exception error:List.of(new IllegalStateException(SECRET),new DataAccessResourceFailureException(SECRET))) {
            int status=error instanceof IllegalStateException?500:503;
            String code=status==500?"INTERNAL_ERROR":"UNAVAILABLE";
            var req=new MockHttpServletRequest();
            String rid=id();
            req.setAttribute("rid",rid);
            req.setAttribute("event","private.invoice");
            req.addHeader("Authorization","Bearer "+user);
            for(int i=0;i<2;i++) {
                var result=api.error(req,error);
                assertEquals(status,result.getStatusCode().value());
                assertEquals(Map.of("requestId",rid,"code",code),result.getBody());
            }
            assertEquals("request",db.queryForObject("SELECT event_type FROM oa_audit WHERE request_id=?",String.class,rid));
            assertTrue(group(monitor(login("mb"),200),code).path("alert").asBoolean());
        }
        var service=mock(WorkspaceService.class);
        doThrow(new DataAccessResourceFailureException(SECRET)).when(service)
            .denied(anyString(),anyString(),anyString(),anyInt(),anyString());
        var req=new MockHttpServletRequest();
        req.setAttribute("rid",id());
        var fallback=new ApiController(service,new FailureRecorder(service)).error(req,new IllegalArgumentException(SECRET));
        assertEquals(500,fallback.getStatusCode().value());
        assertFalse(fallback.getBody().toString().contains(SECRET));
    }
}
