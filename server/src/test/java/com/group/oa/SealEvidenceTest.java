package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:seal-evidence-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@Transactional
class SealEvidenceTest {
    @Autowired WorkspaceService workspace;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;

    String id() { return UUID.randomUUID().toString(); }
    String login(String seat) { return (String)workspace.session("",seat,true,id()).get("token"); }
    JsonNode json(Object... fields) {
        var body = mapper.createObjectNode();
        for(int i=0;i<fields.length;i+=2)
            body.set((String)fields[i], mapper.valueToTree(fields[i+1]));
        return body;
    }
    void denied(String code, Runnable r) { assertEquals(code, assertThrows(ApiError.class,r::run).code()); }

    @Test void permitIsAuthenticatedAndBoundToOneProcessAndOneApproval() {
        var p = new SealPermit();
        String envelope = p.issue("approved-1");
        assertTrue(p.valid(envelope,"approved-1"));
        assertFalse(new SealPermit().valid(envelope,"approved-1"));
        assertFalse(p.valid(envelope,"approved-2"));
        assertFalse(p.valid(envelope+"!","approved-1"));
        assertNotEquals(p.issue("approved-1"),envelope);
    }

    @Test void auditSeatExcludesOperationsAndBusinessViews() {
        var token = login("aud");
        assertEquals(Set.of("actor","auditSeals","serverTime","demoActors"),workspace.view(token).keySet());
        denied("FORBIDDEN",()->workspace.execute(token,id(),id(),"time.punch",json()));
    }

    @Test void directorHasNoEvidenceExportAuthority() {
        String token = login("dir");
        denied("FORBIDDEN",()->workspace.sealEvidence(token,json("sealId","A-DEPT"),id()));
    }

    @Test void swapOfFrozenBodyAfterFinalVoteFailsClosed() {
        var permit = ready();
        db.update("UPDATE seal_request SET source_text='替换金额页' WHERE id=?",permit);
        denied("SEAL_MISMATCH",()->workspace.execute(login("a2"),id(),id(),"seal.execute",json("id",permit)));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM seal_event WHERE object_id=? AND event_code='EXECUTE'",Integer.class,permit));
    }

    private String ready() {
        var req = workspace.execute(login("a1"),id(),id(),"seal.apply",
            json("sealId","A-DEPT","title","试点用印","body","终审原文不可进入审计","mode","ELECTRONIC","count",1));
        String ref = mapper.valueToTree(req.get("result")).get("id").asText();
        workspace.execute(login("ma"),id(),id(),"seal.decide",json("id",ref,"decision","APPROVE"));
        return ref;
    }

    @Test void replayOnceAndExportOnlyFilteredMetadata() {
        String ref = ready();
        String keeper = login("a2"), key = id();
        var body = json("id",ref);
        assertEquals(false,workspace.execute(keeper,id(),key,"seal.execute",body).get("replayed"));
        assertEquals(true,workspace.execute(keeper,id(),key,"seal.execute",body).get("replayed"));
        var token = login("aud");
        JsonNode bundle = mapper.valueToTree(workspace.sealEvidence(token,json("sealId","A-DEPT","empNo","SH01355"),id()));
        assertEquals(1,bundle.path("events").size());
        assertEquals("EXECUTE",bundle.at("/events/0/eventCode").asText());
        assertEquals(4,bundle.get("chainLength").asInt());
        assertFalse(bundle.toString().contains("终审原文"));
        var later = workspace.sealEvidence(token,json("sealId","A-DEPT","until","2000-01-01T00:00:00Z"),id());
        assertEquals(5L,later.get("chainLength"));
        assertEquals(List.of(),later.get("events"));
    }

    @Test void corruptedMiddleEventCannotBeHiddenByAnEmployeeFilter() {
        ready();
        db.update("UPDATE seal_event SET detail='changed' WHERE seal_id='A-DEPT' AND seq_no=2");
        denied("SEAL_AUDIT",()->workspace.sealEvidence(login("aud"),json("sealId","A-DEPT","empNo","SH01355"),id()));
    }

    @Test void deletedTailBlocksExport() {
        ready();
        db.update("DELETE FROM seal_event WHERE seal_id='A-DEPT' AND seq_no=3");
        denied("SEAL_AUDIT",()->workspace.sealEvidence(login("aud"),json("sealId","A-DEPT"),id()));
    }

    @Test void assignedEntityAndBranchAreRechecked() {
        var token = login("aud");
        db.update("UPDATE seal_auditor SET entity_id='another' WHERE assignment_id='aud'");
        denied("FORBIDDEN",()->workspace.sealEvidence(token,json("sealId","A-DEPT"),id()));
    }
}
