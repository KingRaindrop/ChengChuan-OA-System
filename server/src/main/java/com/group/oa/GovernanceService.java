package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.util.*;
import static com.group.oa.GovEntry.*;

@Service
public class GovernanceService {
    private final PeopleGovernance people;
    private final RecordsGovernance records;
    private final JdbcTemplate db;
    private final Clock clock;
    private final Administration admin;
    private static final List<String> WIDGETS=List.of("team","schedule");
    private static final String EVENT="voucher.ready";
    private static final String FIELDS="entity,reference";

    GovernanceService(JdbcTemplate db,Clock clock,PeopleGovernance people,RecordsGovernance records,FinanceService finance) {
        this.db=db;
        this.clock=clock;
        this.people=people;
        this.records=records;
        this.admin=new Administration(db,clock,finance);
    }
    void seed() {
        people.seed();
        records.seed();
        Compliance.seed(db);
        db.update("INSERT INTO gov_vehicle VALUES('SH-01','sh',12000)");
        db.update("INSERT INTO gov_app VALUES('ERP-LAB','dir','p4','SH01354',?,?,TRUE)",EVENT,FIELDS);
        db.update("INSERT INTO gov_layout SELECT id,TRUE,TRUE FROM oa_assignment WHERE role_code IN ('MANAGER','EMPLOYEE','DIRECTOR')");
    }
    private static boolean ordinary(Actor a) { return Set.of("MANAGER","EMPLOYEE","DIRECTOR").contains(a.role()); }
    private boolean local(Actor a) {
        return db.queryForObject("SELECT count(*) FROM oa_dept WHERE id=? AND entity_id='e1' AND branch_id='sh'",
            Integer.class,a.deptId())==1;
    }
    private List<String> layout(Actor a) {
        List<String> items=new ArrayList<>();
        db.query("SELECT team,schedule FROM gov_layout WHERE seat=?",r->{
            if(r.getBoolean(1)) items.add("team");
            if(r.getBoolean(2)) items.add("schedule");
        },a.assignmentId());
        return items;
    }
    // Synthetic offline BI samples only. Never issue a reporting query against operational data.
    private static final Map<String,String> DEMO=Map.of(
        "A","产品设计部 · 出勤率 96% · 预算执行 62% · 工单达标 98%",
        "B","数字技术部 · 出勤率 97% · 预算执行 54% · 工单达标 99%",
        "HQ","上海分部 · 合同将到期 4 份 · 采购中位周期 6 天 · 工时预警 2 项",
        "HR","上海分部 · 出勤率 96% · 工时预警 2 项");
    private void portal(Actor a,List<GovEntry> items,List<String> layout) {
        if(ordinary(a)) for(String id:WIDGETS) {
            boolean team=id.equals("team"), visible=layout.contains(id);
            items.add(new GovEntry("PORTAL",id,team?"部门动态":"日程安排",
                a.deptName()+" · 当前工作空间首页"+(visible?"已显示":"已隐藏"),visible?"ACTIVE":"CLOSED",false,
                List.of(visible?act("gov.toggle","从首页隐藏","從首頁隱藏","Hide widget"):
                    act("gov.toggle","在首页显示","在首頁顯示","Show widget"))));
        }
        boolean view=switch(a.role()) {
            case "MANAGER" -> Set.of("A","B").contains(a.deptId());
            case "DIRECTOR" -> a.deptId().equals("HQ");
            case "HR" -> a.deptId().equals("HR");
            default -> false;
        };
        if(view) items.add(new GovEntry("PORTAL","BI-"+a.deptId(),"管理看板 · 离线样例",
            DEMO.get(a.deptId())+"。仅演示可见范围，无实时取数。","ACTIVE",false,List.of()));
    }
    private Optional<Boolean> app(Actor a) {
        if(!"DIRECTOR".equals(a.role())||!"HQ".equals(a.deptId()))return Optional.empty();
        return db.query("""
            SELECT enabled FROM gov_app WHERE app_id='ERP-LAB' AND owner_seat=? AND owner_person=? AND owner_emp=?
              AND permitted_event=? AND allowed_fields=?
            """,(r,n)->r.getBoolean(1),a.assignmentId(),a.personId(),a.empNo(),EVENT,FIELDS).stream().findFirst();
    }
    private boolean delivered() {
        return db.queryForObject("SELECT count(*) FROM gov_delivery WHERE app_id='ERP-LAB' AND event_key='LAB-001'",Integer.class)>0;
    }
    private GovEntry appEntry(boolean enabled) {
        boolean sent=delivered();
        List<Action> buttons=new ArrayList<>();
        if(enabled&&!sent)buttons.add(act("gov.probe","验证样例事件","驗證樣例事件","Validate sample"));
        buttons.add(enabled?act("gov.disable","暂停应用","暫停應用","Suspend app"):act("gov.enable","恢复应用","恢復應用","Resume app"));
        return new GovEntry("ACCESS","ERP-LAB","ERP 接口 · 本机验证",
            "仅允许 voucher.ready，字段 entity 与 reference。"+(sent?"已登记 LAB-001。":"待登记 LAB-001。")+"无外部投递。",
            enabled?"ACTIVE":"BLOCKED",false,buttons);
    }
    Map<String,Object> view(Actor a) {
        var items=new ArrayList<GovEntry>();
        if(!Set.of("LEGAL","FINANCE").contains(a.role())) items.addAll(people.view(a));
        if(!"HR".equals(a.role())) items.addAll(records.view(a));
        var widgets=ordinary(a)?layout(a):List.<String>of();
        if(local(a)) {
            portal(a,items,widgets);
            if(ordinary(a)) {
                items.add(Compliance.entry(db,a,clock.instant()));
                items.addAll(admin.view(a));
                app(a).ifPresent(enabled->items.add(appEntry(enabled)));
            }
        }
        return Map.of("entries",items,"layout",widgets);
    }
    Object command(Actor a,String action,JsonNode b) {
        if(action.startsWith("people.")) return people.command(a,action,b);
        if(action.startsWith("records.")) return records.command(a,action,b);
        if(!ordinary(a)||!local(a))throw new ApiError(403,"FORBIDDEN");
        String id=Inputs.text(b,"id",128);
        switch(action) {
            case "gov.toggle" -> {
                CollabService.fields(b,"id");
                if(!WIDGETS.contains(id))throw CollabService.invalid();
                String sql="team".equals(id)?"UPDATE gov_layout SET team=NOT team WHERE seat=?":
                    "UPDATE gov_layout SET schedule=NOT schedule WHERE seat=?";
                if(db.update(sql,a.assignmentId())!=1)throw new ApiError(403,"FORBIDDEN");
            }
            case "gov.sign","gov.exam" -> Compliance.command(db,a,clock.instant(),action,id,b);
            case "gov.enable","gov.disable","gov.probe" -> {
                CollabService.fields(b,"id");
                boolean enabled=app(a).orElseThrow(()->new ApiError(403,"FORBIDDEN"));
                if(!"ERP-LAB".equals(id))throw new ApiError(403,"FORBIDDEN");
                if(action.equals("gov.probe")) {
                    if(!enabled||delivered())throw new ApiError(409,"CONFLICT");
                    db.update("INSERT INTO gov_delivery VALUES(?,?,?,?)",id,"LAB-001",
                        "{\"entity\":\"e1\",\"reference\":\"LAB-001\"}",clock.instant());
                } else if(db.update("UPDATE gov_app SET enabled=? WHERE app_id=? AND enabled<>?",
                        action.equals("gov.enable"),id,action.equals("gov.enable"))!=1)throw new ApiError(409,"CONFLICT");
            }
            default -> { return admin.command(a,action,id,b); }
        }
        return Map.of("id",id);
    }
}
