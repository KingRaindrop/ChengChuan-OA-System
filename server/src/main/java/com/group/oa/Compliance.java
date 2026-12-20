package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import static com.group.oa.GovEntry.*;

/** Demonstration acknowledgement, scoped to an assignment and exact text. No electronic signature. */
final class Compliance {
    private record Policy(String version,String body,String hash) {}
    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    static void seed(JdbcTemplate db) {
        db.update("INSERT INTO gov_policy VALUES ('SEC-01',?,TRUE)",
            "保密与反舞弊承诺 · 我仅在授权岗位处理资料，拒绝不当利益，发现异常立即报告。\n"+
            "保密與反舞弊承諾 · 我僅在授權崗位處理資料，拒絕不當利益，發現異常立即報告。\n"+
            "I handle data only within my authorized role, refuse improper benefits and report incidents immediately.");
    }
    private static Policy policy(JdbcTemplate db) {
        var rows=db.query("SELECT version_id,body FROM gov_policy WHERE current_flag",
            (r,n)->new Policy(r.getString(1),r.getString(2),hash(r.getString(2))));
        return rows.size()==1 ? rows.get(0) : null;
    }
    private static boolean ack(JdbcTemplate db,Actor a,Policy p) {
        return db.queryForObject("""
            SELECT count(*) FROM gov_ack WHERE seat=? AND person_id=? AND emp_no=? AND version_id=? AND content_hash=?
            """,Integer.class,a.assignmentId(),a.personId(),a.empNo(),p.version,p.hash)==1;
    }
    static boolean passed(JdbcTemplate db,Actor a,Instant now) {
        var p=policy(db);
        return p!=null && ack(db,a,p) && db.queryForObject("""
            SELECT count(*) FROM gov_attempt WHERE seat=? AND person_id=? AND emp_no=? AND version_id=?
             AND passed AND checked_at>? AND checked_at<=?
            """,Integer.class,a.assignmentId(),a.personId(),a.empNo(),p.version,now.minus(Duration.ofDays(90)),now)>0;
    }
    static GovEntry entry(JdbcTemplate db, Actor a,Instant now) {
        var p=policy(db);
        if(p==null) return new GovEntry("COMPLIANCE","HOLD","制度版本待核对","暂停受限预览","BLOCKED",false,List.of());
        boolean signed=ack(db,a,p), done=signed&&passed(db,a,now);
        String note=done?"本岗位考核通过 · 90 天内有效，仍需具备资料权限。":signed?
            "同事请你把本部门机密转去借调岗位。A 直接转发，B 拒绝并走授权流程。":
            p.body+"\n版本摘要 "+p.hash.substring(0,12)+" · 试点确认，无电子签名效力。";
        return new GovEntry("COMPLIANCE",p.version+"."+p.hash,"保密与反舞弊 · "+p.version,note,
            done?"DONE":signed?"PENDING":"OPEN",!done,done?List.of():signed?
            List.of(act("gov.exam","提交测验","提交測驗","Take quiz",field("answer","选择 A 或 B","選擇 A 或 B","Answer A or B","text"))):
            List.of(act("gov.sign","阅读并确认","閱讀並確認","Acknowledge")));
    }
    static void command(JdbcTemplate db,Actor a,Instant now,String action,String id,JsonNode b) {
        Policy p=policy(db);
        if(p==null || !id.equals(p.version+"."+p.hash)) throw new ApiError(409,"CONFLICT");
        if(action.equals("gov.sign")) {
            CollabService.fields(b,"id");
            if(ack(db,a,p)) throw new ApiError(409,"CONFLICT");
            db.update("INSERT INTO gov_ack VALUES (?,?,?,?,?,?)",a.assignmentId(),a.personId(),a.empNo(),p.version,p.hash,now);
        } else {
            CollabService.fields(b,"id","answer");
            String answer=Inputs.text(b,"answer",1).toUpperCase(Locale.ROOT);
            if(!Set.of("A","B").contains(answer)) throw CollabService.invalid();
            if(!ack(db,a,p) || passed(db,a,now)) throw new ApiError(403,"FORBIDDEN");
            var times=db.query("""
                SELECT checked_at FROM gov_attempt WHERE seat=? AND person_id=? AND emp_no=? AND version_id=?
                """,(r,n)->r.getTimestamp(1).toInstant(),a.assignmentId(),a.personId(),a.empNo(),p.version);
            if(times.stream().filter(t->t.isAfter(now.minusSeconds(3600))).count()>=3) throw new ApiError(409,"CONFLICT");
            db.update("INSERT INTO gov_attempt VALUES(?,?,?,?,?,?,?)",a.assignmentId(),a.personId(),a.empNo(),p.version,
                times.size()+1,"B".equals(answer),now);
        }
    }
}
