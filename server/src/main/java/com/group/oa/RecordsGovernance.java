package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

import static com.group.oa.GovEntry.act;
import static com.group.oa.GovEntry.field;

/** Synthetic internal reviews and directed correspondence. No external signing or payment channel. */
@Service
public class RecordsGovernance {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;
    private final SealService seals;

    public RecordsGovernance(JdbcTemplate db, Directory directory, Clock clock, SealService seals) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
        this.seals = seals;
    }

    public void seed() {
        db.update("INSERT INTO rec_issuer VALUES ('e1')");
        db.update("""
            INSERT INTO rec_counterparty VALUES
              ('e1','S001','青浦试点服务商',TRUE),('e1','S002','嘉定试点供应商',TRUE),
              ('e1','S099','停用试点供应商',FALSE)
            """);
        db.update("""
            INSERT INTO rec_grant(seat_id,person_id,emp_no,dept_id,role_code,entity_id,branch_id,clearance,may_create)
            SELECT a.id,a.person_id,p.emp_no,d.id,a.role_code,d.entity_id,d.branch_id,
                   CASE WHEN a.id IN ('a2','b2') THEN 1 ELSE 2 END, a.id IN ('a1','b1')
              FROM oa_assignment a JOIN oa_person p ON a.person_id=p.id JOIN oa_dept d ON d.id=a.dept_id
             WHERE a.id IN ('a1','a2','b1','b2','ma','mb','dir','finance','legal')
            """);
    }

    private static ApiError invalid() { return new ApiError(400,"INVALID_INPUT"); }
    private static ApiError forbidden() { return new ApiError(403,"FORBIDDEN"); }
    private static ApiError conflict() { return new ApiError(409,"CONFLICT"); }
    private static void require(boolean ok) { if (!ok) throw forbidden(); }
    private static void changed(int count) { if (count != 1) throw conflict(); }
    private static void fields(JsonNode body, String... keys) {
        if (body.size() != keys.length + 1) throw invalid();
        for (String key : keys) if (!body.has(key)) throw invalid();
    }
    private LocalDate today() { return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))); }
    private LocalDate dueOn(JsonNode body) {
        try {
            LocalDate day = LocalDate.parse(Inputs.text(body,"due",10));
            if (day.isBefore(today()) || day.isAfter(today().plusYears(10))) throw invalid();
            return day;
        } catch (DateTimeParseException bad) { throw invalid(); }
    }
    private static String sha(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private record Domain(String entity, String branch, String dept) {
        boolean contains(Seat s, String role, int level) {
            return s!=null && entity.equals(s.entity) && branch.equals(s.branch)
                && s.role.equals(role) && s.level>=level;
        }
        boolean local(Seat s, String role, int level) {
            return contains(s,role,level) && dept.equals(s.dept);
        }
    }
    private record Seat(String id,String person,String dept,String role,String manager,String entity,
                        String branch,int level,boolean creator) {
        Domain domain() { return new Domain(entity,branch,dept); }
    }
    private Map<String,Seat> roster() {
        return db.query("""
            SELECT g.*,a.manager_id FROM rec_grant g
              JOIN oa_assignment a ON a.id=g.seat_id AND a.active AND a.role_code=g.role_code
                 AND a.dept_id=g.dept_id AND a.person_id=g.person_id
              JOIN oa_person p ON p.id=g.person_id AND p.active AND p.emp_no=g.emp_no
              JOIN oa_dept d ON d.id=g.dept_id AND d.entity_id=g.entity_id AND d.branch_id=g.branch_id
             WHERE g.enabled ORDER BY g.seat_id
            """,(r,i)->new Seat(r.getString("seat_id"),r.getString("person_id"),r.getString("dept_id"),
            r.getString("role_code"),r.getString("manager_id"),r.getString("entity_id"),
            r.getString("branch_id"),r.getInt("clearance"),r.getBoolean("may_create")))
            .stream().collect(Collectors.toMap(Seat::id,s->s));
    }
    private static boolean independent(Seat... actors) {
        return Arrays.stream(actors).map(Seat::person).distinct().count()==actors.length;
    }
    private Seat current(Actor actor, Map<String,Seat> staff) {
        require(actor.equals(directory.require(actor.assignmentId())));
        Seat a = staff.get(actor.assignmentId());
        if (a!=null) require(a.person.equals(actor.personId()) && a.dept.equals(actor.deptId())
            && a.role.equals(actor.role()) && Objects.equals(a.manager,actor.managerId()));
        return a;
    }

    @Transactional(readOnly=true)
    public List<GovEntry> view(Actor actor) {
        Map<String,Seat> staff = roster();
        Seat a = current(actor,staff);
        if (a==null) return List.of();
        var entries = new ArrayList<GovEntry>();
        contractEntries(a,staff,entries);
        dispatchEntries(a,staff,entries);
        return entries;
    }

    @Transactional
    public Object command(Actor actor,String action,JsonNode body) {
        var staff = roster();
        Seat a = current(actor,staff);
        require(a!=null);
        if (!body.isObject()) throw invalid();
        String id = Inputs.text(body,"id",64);
        String result = switch (action) {
            case "records.create" -> create(a,staff,body,template(id),null);
            case "records.revise","records.approve","records.rework","records.link","records.confirm",
                 "records.reopen","records.stop","records.inspect","records.payment" ->
                contract(actor,a,action,id,body);
            case "records.draft" -> draft(a,staff,id,body);
            case "records.issue","records.refuse","records.receipt","records.report",
                 "records.remind","records.accept" -> dispatch(a,action,id,body);
            default -> throw invalid();
        };
        return Map.of("id",result);
    }

    private record Template(String id,String title,String terms) {}
    private static final List<Template> TEMPLATES = List.of(
        new Template("SERVICE-1","服务合同","分阶段提交服务成果，业务验收后按实际完成额结算。"),
        new Template("GOODS-1","采购合同","按批次交货并核对清单，不合格部分暂缓结算。"));
    private static Template template(String id) {
        return TEMPLATES.stream().filter(t->t.id.equals(id)).findFirst().orElseThrow(RecordsGovernance::invalid);
    }
    private record Content(String id,int version,Template template,Domain domain,String owner,String party,
                           String name,int amount,LocalDate due,String terms) {
        String title() { return template.title+" · "+name+" · v"+version; }
        String text() {
            return "内部核稿演示，无对外签章效力。"+template.title+"（"+template.id+"）"
                +"\n编号 "+id+" v"+version+" · "+domain.entity+"/"+domain.branch+"/"+domain.dept+" · "+owner
                +"\n相对方 "+name+"（"+party+"） · 人民币 "+amount+" 元 · 履约期限 "+due
                +"\n"+template.terms+"\n补充条款 "+terms;
        }
    }
    private record Contract(Content doc,String manager,String finance,String legal,String stage,String text,
                            String digest,String managerNote,String financeNote,String legalNote,
                            String returnNote,String seal,int accepted,int paid) {
        boolean valid() { return text.equals(doc.text()) && digest.equals(sha(text)); }
        boolean visible(Seat a) {
            return doc.owner.equals(a.id) || manager.equals(a.id) || finance.equals(a.id)
                || legal.equals(a.id) && managerNote!=null && financeNote!=null;
        }
        boolean reviewer(Seat a) {
            return ("REVIEW".equals(stage) && (manager.equals(a.id) && managerNote==null
                || finance.equals(a.id) && financeNote==null)) || "LEGAL".equals(stage) && legal.equals(a.id);
        }
    }
    private static final RowMapper<Contract> CONTRACT = (r,n)->new Contract(
        new Content(r.getString("id"),r.getInt("version_no"),template(r.getString("template_id")),
            new Domain(r.getString("entity_id"),r.getString("branch_id"),r.getString("dept_id")),
            r.getString("owner_id"),r.getString("party_code"),r.getString("party_name"),
            r.getInt("total_yuan"),r.getObject("due_on",LocalDate.class),r.getString("terms")),
        r.getString("manager_id"),r.getString("finance_id"),r.getString("legal_id"),r.getString("stage"),
        r.getString("doc_text"),r.getString("digest"),r.getString("manager_note"),r.getString("finance_note"),
        r.getString("legal_note"),r.getString("return_note"),r.getString("seal_request"),
        r.getInt("accepted_yuan"),r.getInt("paid_yuan"));

    private static boolean route(Map<String,Seat> staff,Domain scope,String ownerId,String managerId,
                                 String financeId,String legalId) {
        Seat owner=staff.get(ownerId), manager=staff.get(managerId), finance=staff.get(financeId), legal=staff.get(legalId);
        return scope.local(owner,"EMPLOYEE",2) && owner.creator && scope.local(manager,"MANAGER",2)
            && manager.id.equals(owner.manager) && scope.contains(finance,"FINANCE",2)
            && scope.contains(legal,"LEGAL",2) && independent(owner,manager,finance,legal);
    }
    private static boolean route(Map<String,Seat> staff,Contract c) {
        return route(staff,c.doc.domain,c.doc.owner,c.manager,c.finance,c.legal);
    }
    private String party(Domain domain,String code) {
        return db.queryForList("""
            SELECT party_name FROM rec_counterparty WHERE entity_id=? AND party_code=? AND approved FOR UPDATE
            """, String.class,domain.entity,code).stream().findFirst().orElseThrow(RecordsGovernance::conflict);
    }

    private String create(Seat a,Map<String,Seat> staff,JsonNode body,Template t,Contract prior) {
        fields(body,"party","amount","due","terms");
        Domain domain = a.domain();
        require(route(staff,domain,a.id,a.manager,"finance","legal"));
        String code=Inputs.text(body,"party",16), terms=Inputs.text(body,"terms",900);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(terms)) throw invalid();
        Content f = new Content("CT-"+UUID.randomUUID(),prior==null?1:prior.doc.version+1,t,domain,a.id,
            code,party(domain,code),Inputs.number(body,"amount",1,10_000_000),dueOn(body),terms);
        if (prior!=null) changed(db.update("""
            UPDATE rec_contract SET stage='SUPERSEDED' WHERE id=? AND stage='RETURNED'
            """,prior.doc.id));
        db.update("""
            INSERT INTO rec_contract(id,prior_id,version_no,template_id,owner_id,manager_id,finance_id,legal_id,
                entity_id,branch_id,dept_id,party_code,party_name,total_yuan,due_on,terms,doc_text,digest,stage,created_at)
            VALUES(?,?,?,?,?,?,'finance','legal', ?,?,?,?,?,?,?,?, ?,?,'REVIEW',?)
            """,f.id,prior==null?null:prior.doc.id,f.version,t.id,a.id,a.manager,domain.entity,domain.branch,
            domain.dept,code,f.name,f.amount,f.due,terms,f.text(),sha(f.text()),clock.instant());
        return f.id;
    }

    private String contract(Actor actor,Seat a,String action,String id,JsonNode body) {
        Contract c = db.query("SELECT * FROM rec_contract WHERE id=? FOR UPDATE",CONTRACT,id)
            .stream().findFirst().orElseThrow(RecordsGovernance::forbidden);
        // A change in the review chain while waiting for a concurrent vote revokes the old route.
        var staff=roster();
        require(a.equals(staff.get(a.id)) && c.visible(a) && route(staff,c));
        if (!c.valid()) throw conflict();
        Content f = c.doc;
        boolean owner = a.id.equals(f.owner);
        if (action.equals("records.revise")) {
            require(owner);
            if (!c.stage.equals("RETURNED")) throw conflict();
            return create(a,staff,body,f.template,c);
        }
        if (action.equals("records.rework") || action.equals("records.stop")) {
            fields(body,"note");
            String note = Inputs.text(body,"note",300);
            boolean stop = action.equals("records.stop");
            require(stop ? c.legal.equals(a.id) && Set.of("FROZEN","ACTIVE").contains(c.stage) : c.reviewer(a));
            changed(db.update("""
                UPDATE rec_contract SET stage=?,return_by=?,return_note=? WHERE id=? AND stage=?
                """,stop?"STOPPED":"RETURNED",a.id,note,id,c.stage));
            return id;
        }
        if (action.equals("records.reopen")) {
            fields(body);
            require(owner && c.stage.equals("SEALING"));
            if (!Set.of("REJECTED","WITHDRAWN").contains(sealStage(c,true))) throw conflict();
            changed(db.update("""
                UPDATE rec_contract SET stage='RETURNED',return_by=?,return_note='核稿已退回或撤销，请修订后重审'
                WHERE id=? AND stage='SEALING'
                """,a.id,id));
            return id;
        }
        if (!f.name.equals(party(f.domain,f.party))) throw conflict();
        switch (action) {
            case "records.approve" -> {
                fields(body,"note");
                require(c.reviewer(a));
                String note=Inputs.text(body,"note",300);
                if (a.id.equals(c.legal)) {
                    changed(db.update("""
                        UPDATE rec_contract SET stage='FROZEN',legal_note=?,frozen_at=?
                        WHERE id=? AND stage='LEGAL' AND manager_note IS NOT NULL AND finance_note IS NOT NULL
                        """,note,clock.instant(),id));
                } else {
                    String manager=a.id.equals(c.manager)?note:c.managerNote;
                    String finance=a.id.equals(c.finance)?note:c.financeNote;
                    changed(db.update("""
                        UPDATE rec_contract SET stage=?,manager_note=?,finance_note=? WHERE id=? AND stage='REVIEW'
                        """,manager!=null && finance!=null?"LEGAL":"REVIEW",manager,finance,id));
                }
            }
            case "records.link" -> {
                fields(body);
                require(owner);
                if (!c.stage.equals("FROZEN") || today().isAfter(f.due)) throw conflict();
                // Only the server may bind a seal request. This is a departmental internal proofread.
                String sid = seals.command(actor,"seal.apply",JsonNodeFactory.instance.objectNode()
                    .put("sealId",a.dept+"-DEPT").put("title",f.title()).put("body",c.text)
                    .put("mode","ELECTRONIC").put("count",1)).get("id");
                changed(db.update("""
                    UPDATE rec_contract SET stage='SEALING',seal_request=? WHERE id=? AND stage='FROZEN'
                    """,sid,id));
            }
            case "records.confirm" -> {
                fields(body);
                require(owner);
                if (!c.stage.equals("SEALING") || !"ARCHIVED".equals(sealStage(c,true))) throw conflict();
                changed(db.update("""
                    UPDATE rec_contract SET stage='ACTIVE',activated_at=? WHERE id=? AND stage='SEALING'
                    """,clock.instant(),id));
            }
            case "records.inspect","records.payment" -> {
                fields(body,"voucher","amount");
                boolean pay=action.equals("records.payment");
                require(a.id.equals(pay?c.finance:c.manager));
                if (!c.stage.equals("ACTIVE") || !"ARCHIVED".equals(sealStage(c,true))) throw conflict();
                int amount=Inputs.number(body,"amount",1,10_000_000);
                int accepted=c.accepted+(pay?0:amount), paid=c.paid+(pay?amount:0);
                if (paid>accepted || accepted>f.amount) throw conflict();
                String voucher=Inputs.text(body,"voucher",64).toUpperCase(Locale.ROOT);
                if (!voucher.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) throw invalid();
                try {
                    db.update("INSERT INTO rec_post VALUES(?,?,?,?,?,?,?)",f.domain.entity,pay?"PAYMENT":"INSPECT",
                        voucher,id,amount,a.id,clock.instant());
                } catch (DuplicateKeyException duplicate) { throw conflict(); }
                changed(db.update("""
                    UPDATE rec_contract SET stage=?,accepted_yuan=?,paid_yuan=? WHERE id=? AND stage='ACTIVE'
                    """,paid==f.amount?"DONE":"ACTIVE",accepted,paid,id));
            }
            default -> throw invalid();
        }
        return id;
    }

    private String sealStage(Contract c,boolean lock) {
        Content f=c.doc;
        return db.queryForList("""
            SELECT stage FROM seal_request WHERE id=? AND seal_id=? AND seal_type='DEPARTMENT'
              AND entity_id=? AND branch_id=? AND dept_id=? AND applicant_id=? AND applicant_person=(
                SELECT person_id FROM rec_grant WHERE seat_id=?)
              AND manager_id=? AND manager_person=(SELECT person_id FROM rec_grant WHERE seat_id=?)
              AND title=? AND source_text=? AND content_digest=? AND use_mode='ELECTRONIC' AND copies=1
              AND (stage<>'ARCHIVED' OR (manager_vote='APPROVE' AND actual_count=1 AND executed_at IS NOT NULL))
            """+(lock?" FOR UPDATE":""),String.class,c.seal,f.domain.dept+"-DEPT",f.domain.entity,
            f.domain.branch,f.domain.dept,f.owner,f.owner,c.manager,c.manager,f.title(),c.text,c.digest)
            .stream().findFirst().orElse("MISMATCH");
    }

    private static GovEntry.Action form(boolean revise) {
        return act(revise?"records.revise":"records.create",revise?"修订重审":"起草送审",
            revise?"修訂重審":"起草送審",revise?"Revise and resubmit":"Submit draft",
            field("party","相对方代码","相對方代碼","Counterparty code","text"),
            field("amount","总额（元）","總額（元）","Total (CNY)","number"),
            field("due","履约期限","履約期限","Due date","date"),
            field("terms","补充条款","補充條款","Terms","text"));
    }
    private static GovEntry.Action posting(boolean pay) {
        return act(pay?"records.payment":"records.inspect",pay?"登记模拟付款":"登记验收",
            pay?"登記模擬付款":"登記驗收",pay?"Record simulated payment":"Record acceptance",
            field("voucher","凭证号（英文或数字）","憑證號（英文或數字）","Voucher (letters or digits)","text"),
            field("amount","金额（元）","金額（元）","Amount (CNY)","number"));
    }
    private static String state(String stage) {
        return switch(stage) {
            case "DONE" -> "DONE";
            case "ACTIVE","ISSUED" -> "ACTIVE";
            case "FROZEN" -> "PENDING";
            case "RETURNED","STOPPED" -> "BLOCKED";
            case "SUPERSEDED","REFUSED" -> "CLOSED";
            default -> "PENDING";
        };
    }
    private void contractEntries(Seat a,Map<String,Seat> staff,List<GovEntry> entries) {
        if (a.creator && route(staff,a.domain(),a.id,a.manager,"finance","legal")) {
            for (Template t : TEMPLATES) entries.add(new GovEntry("CONTRACT",t.id,t.title+"范本 · v1",
                t.terms+" 可选 S001 青浦试点服务商、S002 嘉定试点供应商。S099 已停用。仅限内部试拟。",
                "OPEN",false,List.of(form(false))));
        }
        for (Contract c : db.query("""
            SELECT * FROM rec_contract WHERE owner_id=? OR manager_id=? OR finance_id=? OR legal_id=?
            ORDER BY created_at DESC,id
            """,CONTRACT,a.id,a.id,a.id,a.id)) {
            if (!c.visible(a) || !route(staff,c) || !c.valid()) continue;
            var actions = new ArrayList<GovEntry.Action>();
            Content f=c.doc;
            boolean owner=f.owner.equals(a.id);
            String seal=c.seal==null?"":sealStage(c,false);
            String status=switch (c.stage) {
                case "REVIEW" -> "业务与财务会签";
                case "LEGAL" -> "待法务复审";
                case "FROZEN" -> "定稿待内部核对";
                case "SEALING" -> switch (seal) {
                    case "ARCHIVED" -> "待核对归档";
                    case "WITHDRAWN","REJECTED" -> "用印已撤回或退回";
                    case "MISMATCH" -> "用印记录不符，停止流转";
                    default -> "请在用印台办理内部核稿，失效后可先撤回用印";
                };
                case "ACTIVE" -> "履约中";
                case "DONE" -> "模拟结清";
                case "RETURNED" -> "待修订";
                case "SUPERSEDED" -> "历史版本";
                default -> "法务已暂停";
            };
            String detail=status+" · "+c.text+"\n业务 "+Objects.toString(c.managerNote,"待审")
                +" · 财务 "+Objects.toString(c.financeNote,"待审")+" · 法务 "+Objects.toString(c.legalNote,"待审")
                +(c.returnNote==null?"":" · 说明 "+c.returnNote)+"\nSHA-256 "+c.digest;
            if (c.reviewer(a)) {
                actions.add(act("records.approve","同意","同意","Approve",
                    field("note","审查意见","審查意見","Review note","text")));
                actions.add(act("records.rework","退回修订","退回修訂","Return for revision",
                    field("note","退回原因","退回原因","Reason","text")));
            }
            if (owner && c.stage.equals("RETURNED")) actions.add(form(true));
            if (owner && c.stage.equals("FROZEN")) actions.add(act("records.link",
                "发起部门章内部核稿","發起部門章內部核稿","Request internal seal review"));
            if (owner && c.stage.equals("SEALING")) {
                if ("ARCHIVED".equals(seal)) actions.add(act("records.confirm","核对归档","核對歸檔","Verify archive"));
                if (Set.of("WITHDRAWN","REJECTED").contains(seal)) actions.add(act("records.reopen",
                    "退回重审","退回重審","Reopen review"));
            }
            if (Set.of("ACTIVE","DONE","STOPPED").contains(c.stage)) {
                detail+="\n已验收 "+c.accepted+" 元 · 模拟付款 "+c.paid+" 元";
                if (c.stage.equals("ACTIVE")) {
                    if (!f.due.isAfter(today().plusDays(7))) detail+=f.due.isBefore(today())?" · 已逾期":" · 七日内到期";
                    if (c.manager.equals(a.id) && c.accepted<f.amount) actions.add(posting(false));
                    if (c.finance.equals(a.id) && c.paid<c.accepted) actions.add(posting(true));
                }
            }
            boolean todo=!actions.isEmpty();
            if (c.legal.equals(a.id) && Set.of("FROZEN","ACTIVE").contains(c.stage))
                actions.add(act("records.stop","暂停履约","暫停履約","Stop processing",
                    field("note","原因","原因","Reason","text")));
            entries.add(new GovEntry("CONTRACT",f.id,f.title(),detail,state(c.stage),todo,actions));
        }
    }

    private record Dispatch(String id,Domain domain,String manager,String director,int level,String title,
                            String text,LocalDate due,String stage,int year,int number) {
        boolean issued() { return stage.equals("ISSUED") || stage.equals("DONE"); }
        String heading() {
            return issued()?domain.entity+"〔"+year+"〕"+number+" 号 · "+title:title;
        }
        boolean supervisor(Seat a) {
            return manager.equals(a.id) && domain.local(a,"MANAGER",level)
                || director.equals(a.id) && domain.contains(a,"DIRECTOR",level);
        }
        boolean recipient(Seat a) { return domain.local(a,"EMPLOYEE",level) && manager.equals(a.manager); }
    }
    private static final RowMapper<Dispatch> DISPATCH=(r,n)->new Dispatch(r.getString("id"),
        new Domain(r.getString("entity_id"),r.getString("branch_id"),r.getString("dept_id")),
        r.getString("manager_id"),r.getString("director_id"),r.getInt("doc_level"),r.getString("title"),
        r.getString("doc_text"),r.getObject("due_on",LocalDate.class),r.getString("stage"),
        r.getInt("issued_year"),r.getInt("serial_no"));
    private record Delivery(String seat,boolean received,String report,int reminds) {}
    private static final RowMapper<Delivery> DELIVERY=(r,n)->new Delivery(r.getString("seat_id"),
        r.getTimestamp("received_at")!=null,r.getString("report_text"),r.getInt("reminds"));
    private List<Delivery> deliveries(String id) {
        return db.query("SELECT * FROM rec_delivery WHERE dispatch_id=? ORDER BY seat_id",DELIVERY,id);
    }
    private static boolean supervisors(Domain scope,Seat manager,Seat director,int level) {
        return scope.local(manager,"MANAGER",level) && scope.contains(director,"DIRECTOR",level)
            && director.id.equals(manager.manager) && independent(manager,director);
    }
    private static boolean target(Domain scope,Seat manager,Seat director,Seat member,int level) {
        return scope.local(member,"EMPLOYEE",level) && manager.id.equals(member.manager)
            && independent(manager,director,member);
    }

    private String draft(Seat a,Map<String,Seat> staff,String form,JsonNode body) {
        fields(body,"title","text","level","targets","due");
        int level=Inputs.number(body,"level",1,2);
        Seat director=staff.get(a.manager);
        require(form.equals("DRAFT-"+a.dept) && supervisors(a.domain(),a,director,level));
        var recipients = new TreeSet<String>();
        for (String raw : Inputs.text(body,"targets",500).split("[,，]",-1)) {
            String id=raw.strip();
            if (id.isEmpty() || !recipients.add(id)) throw invalid();
            require(target(a.domain(),a,director,staff.get(id),level));
        }
        String id="DO-"+UUID.randomUUID();
        db.update("""
            INSERT INTO rec_dispatch(id,entity_id,branch_id,dept_id,manager_id,director_id,doc_level,title,
                doc_text,due_on,stage,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,'DRAFT',?)
            """,id,a.entity,a.branch,a.dept,a.id,director.id,level,Inputs.text(body,"title",80),
            Inputs.text(body,"text",1500),dueOn(body),clock.instant());
        for (String seat : recipients) db.update("INSERT INTO rec_delivery(dispatch_id,seat_id) VALUES(?,?)",id,seat);
        return id;
    }

    private String dispatch(Seat a,String action,String id,JsonNode body) {
        boolean recipient=action.equals("records.receipt") || action.equals("records.report");
        Dispatch d=db.query("SELECT * FROM rec_dispatch WHERE id=?"+(recipient?"":" FOR UPDATE"),DISPATCH,id)
            .stream().findFirst().orElseThrow(RecordsGovernance::forbidden);
        if (recipient) {
            require(d.recipient(a) && d.issued());
            // No hot lock on the parent. Only this assignment may update its own pre-existing row.
            Delivery own=db.query("SELECT * FROM rec_delivery WHERE dispatch_id=? AND seat_id=? FOR UPDATE",
                DELIVERY,id,a.id).stream().findFirst().orElseThrow(RecordsGovernance::forbidden);
            require(a.equals(roster().get(a.id)));
            if (action.equals("records.receipt")) {
                fields(body);
                if (!own.received) changed(db.update("""
                    UPDATE rec_delivery SET received_at=?
                    WHERE dispatch_id=? AND seat_id=? AND received_at IS NULL
                    """,clock.instant(),id,a.id));
            } else {
                fields(body,"note");
                if (!own.received || own.report!=null || !d.stage.equals("ISSUED")) throw conflict();
                changed(db.update("""
                    UPDATE rec_delivery SET reported_at=?,report_text=?
                    WHERE dispatch_id=? AND seat_id=? AND received_at IS NOT NULL AND reported_at IS NULL
                    """,clock.instant(),Inputs.text(body,"note",500),id,a.id));
            }
            return id;
        }
        fields(body);
        var staff=roster();
        Seat manager=staff.get(d.manager), director=staff.get(d.director);
        require(a.equals(staff.get(a.id)) && d.supervisor(a) && supervisors(d.domain,manager,director,d.level));
        if (action.equals("records.issue") || action.equals("records.refuse")) {
            require(a.id.equals(d.director));
            if (!d.stage.equals("DRAFT")) throw conflict();
            if (action.equals("records.refuse")) {
                changed(db.update("UPDATE rec_dispatch SET stage='REFUSED' WHERE id=? AND stage='DRAFT'",id));
                return id;
            }
            List<Delivery> recipients=deliveries(id);
            if (recipients.isEmpty() || d.due.isBefore(today())) throw conflict();
            for (Delivery row : recipients)
                require(target(d.domain,manager,director,staff.get(row.seat),d.level));
            db.queryForObject("SELECT entity_id FROM rec_issuer WHERE entity_id=? FOR UPDATE",String.class,d.domain.entity);
            int year=today().getYear();
            int serial=db.queryForObject("""
                SELECT COALESCE(MAX(serial_no),0)+1 FROM rec_dispatch WHERE entity_id=? AND issued_year=?
                """,Integer.class,d.domain.entity,year);
            changed(db.update("""
                UPDATE rec_dispatch SET stage='ISSUED',issued_at=?,issued_year=?,serial_no=? WHERE id=? AND stage='DRAFT'
                """,clock.instant(),year,serial,id));
        } else {
            require(a.id.equals(d.manager));
            if (!d.stage.equals("ISSUED")) throw conflict();
            if (action.equals("records.remind")) {
                if (db.update("""
                    UPDATE rec_delivery SET reminds=reminds+1,reminded_at=?
                    WHERE dispatch_id=? AND reported_at IS NULL
                    """,clock.instant(),id)==0) throw conflict();
            } else {
                changed(db.update("""
                    UPDATE rec_dispatch SET stage='DONE',accepted_at=? WHERE id=? AND stage='ISSUED'
                      AND EXISTS (SELECT 1 FROM rec_delivery WHERE dispatch_id=?)
                      AND NOT EXISTS (SELECT 1 FROM rec_delivery WHERE dispatch_id=? AND reported_at IS NULL)
                    """,clock.instant(),id,id,id));
            }
        }
        return id;
    }

    private void dispatchEntries(Seat a,Map<String,Seat> staff,List<GovEntry> entries) {
        if (a.role.equals("MANAGER") && supervisors(a.domain(),a,staff.get(a.manager),1)) {
            String targets=staff.values().stream().filter(m->target(a.domain(),a,staff.get(a.manager),m,1))
                .sorted(Comparator.comparing(Seat::id)).map(m->m.id+"（最高 "+m.level+" 级）")
                .collect(Collectors.joining("、"));
            entries.add(new GovEntry("DISPATCH","DRAFT-"+a.dept,"部门公文拟稿",
                "密级 1 为内部，2 为部门机密。指定任职 "+targets+"。签发后按法人和年度编号。",
                "OPEN",false,List.of(act("records.draft","起草送签","起草送簽","Draft notice",
                field("title","标题","標題","Title","text"),
                field("text","正文","正文","Body","text"),
                field("level","密级（1 或 2）","密級（1 或 2）","Classification (1 or 2)","number"),
                field("targets","任职编号，逗号分隔","任職編號，逗號分隔","Seats, comma separated","text"),
                field("due","办理期限","辦理期限","Due date","date")))));
        }
        for (Dispatch d : db.query("""
            SELECT d.* FROM rec_dispatch d WHERE d.manager_id=? OR d.director_id=?
              OR (d.stage IN ('ISSUED','DONE') AND EXISTS (
                SELECT 1 FROM rec_delivery r WHERE r.dispatch_id=d.id AND r.seat_id=?))
            ORDER BY d.created_at DESC,d.id
            """,DISPATCH,a.id,a.id,a.id)) {
            var buttons=new ArrayList<GovEntry.Action>();
            String detail=(d.level==1?"内部":"部门机密")+" · "+d.domain.dept+" · 办理期限 "+d.due
                +(d.stage.equals("ISSUED") && d.due.isBefore(today())?" · 已逾期":"")+"\n"+d.text;
            boolean todo=false;
            if (d.supervisor(a)) {
                if (!supervisors(d.domain,staff.get(d.manager),staff.get(d.director),d.level)) continue;
                var rows=deliveries(d.id);
                long received=rows.stream().filter(Delivery::received).count();
                long done=rows.stream().filter(r->r.report!=null).count();
                detail+="\n签收 "+received+"/"+rows.size()+" · 办结 "+done+"/"+rows.size();
                for (Delivery row : rows) {
                    detail+="\n"+row.seat+" · "+(row.report!=null?"已反馈":row.received?"已签收":"待签收")
                        +" · 催办 "+row.reminds+" 次"+(row.report!=null && a.id.equals(d.manager)?" · "+row.report:"");
                }
                if (d.stage.equals("DRAFT") && a.id.equals(d.director)) {
                    buttons.add(act("records.issue","签发","簽發","Issue"));
                    buttons.add(act("records.refuse","驳回","駁回","Reject"));
                    todo=true;
                } else if (d.stage.equals("ISSUED") && a.id.equals(d.manager)) {
                    if (done==rows.size()) {
                        buttons.add(act("records.accept","验收归档","驗收歸檔","Accept and archive"));
                        todo=true;
                    } else buttons.add(act("records.remind","催办未结项","催辦未結項","Remind outstanding seats"));
                }
            } else if (d.recipient(a) && d.issued()) {
                var own=db.query("SELECT * FROM rec_delivery WHERE dispatch_id=? AND seat_id=?",DELIVERY,d.id,a.id);
                if (own.isEmpty()) continue;
                Delivery r=own.get(0);
                detail+="\n催办 "+r.reminds+" 次"+(r.report==null?"":" · 已反馈 "+r.report);
                if (!r.received) buttons.add(act("records.receipt","签收公文","簽收公文","Acknowledge"));
                else if (r.report==null) buttons.add(act("records.report","反馈办理结果","回報辦理結果","Report completion",
                    field("note","办理结果","辦理結果","Outcome","text")));
                todo=!buttons.isEmpty();
            } else continue;
            entries.add(new GovEntry("DISPATCH",d.id,d.heading(),detail,state(d.stage),todo,buttons));
        }
    }
}

