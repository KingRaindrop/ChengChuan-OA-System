package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import static com.group.oa.GovEntry.*;

/** The pilot keeps synthetic host attestations. It does not send gate codes or control a vehicle. */
final class Administration {
    private final JdbcTemplate db;
    private final Clock clock;
    private final FinanceService finance;
    private static final ZoneId Z=ZoneId.of("Asia/Shanghai");
    private static final String CAR="SH-01";
    private static final Map<String,String> LABEL=Map.of("VISIT","访客预约","CAR","公务用车","HOST","商务接待");
    private static final Field START=field("start","开始时间（上海）","開始時間（上海）","Start (Shanghai)","datetime-local");
    private static final Field END=field("end","结束时间（上海）","結束時間（上海）","End (Shanghai)","datetime-local");
    private static final Field AMOUNT=field("amountCents","金额（人民币分）","金額（人民幣分）","Amount (CNY cents)","number");
    private static final Field INVOICE=field("invoiceNo","票号（6 至 64 位字母或数字）","票號（6 至 64 位字母或數字）","Invoice (6-64 letters or digits)","text");

    Administration(JdbcTemplate db,Clock clock,FinanceService finance) { this.db=db;this.clock=clock;this.finance=finance; }
    private record Booking(String id,String seat,String person,String manager,String kind,Instant start,Instant end,
                           String details,int amount,String status,Integer km,String ref,String expense) {}
    private List<Booking> rows(Actor a,String id) {
        boolean manager=a.role().equals("MANAGER");
        return db.query("""
            SELECT b.* FROM gov_booking b JOIN oa_assignment s ON s.id=b.seat JOIN oa_person p ON p.id=s.person_id
              JOIN oa_assignment m ON m.id=b.manager JOIN oa_person h ON h.id=m.person_id
             WHERE s.dept_id=? AND s.active AND p.active AND s.person_id=b.person_id AND s.manager_id=b.manager
               AND s.role_code='EMPLOYEE' AND s.dept_id=b.dept_id AND p.emp_no=b.emp_no
               AND m.role_code='MANAGER' AND m.active AND h.active AND h.id=b.manager_person
               AND h.emp_no=b.manager_emp AND m.dept_id=b.dept_id AND h.id<>p.id
               AND ((b.seat=? AND b.person_id=?) OR (b.manager=? AND b.person_id<>? AND ?=TRUE))
               AND (?='' OR b.id=?) ORDER BY b.start_at DESC,b.id
            """+(id.isEmpty()?"":" FOR UPDATE"),(r,n)->new Booking(r.getString("id"),r.getString("seat"),
                r.getString("person_id"),r.getString("manager"),r.getString("kind"),r.getTimestamp("start_at").toInstant(),
                r.getTimestamp("end_at").toInstant(),r.getString("details"),r.getInt("amount_cents"),r.getString("status"),
                r.getObject("km",Integer.class),r.getString("entry_ref"),r.getString("expense_id")),
                a.deptId(),a.assignmentId(),a.personId(),a.assignmentId(),a.personId(),manager,id,id);
    }
    private boolean applicant(Actor a) {return "EMPLOYEE".equals(a.role())&&a.managerId()!=null;}
    List<GovEntry> view(Actor a) {
        var result=new ArrayList<GovEntry>();
        if(applicant(a)) {
            result.add(new GovEntry("ADMIN","VISIT","访客预约 · 授权区域","访客样例 V001、V002。V099 已停用。仅限 SH-LOBBY，禁止进入机房。","OPEN",false,
                List.of(act("gov.book","预约来访","預約來訪","Plan visit",START,END,
                    field("visitor","访客代号","訪客代號","Visitor ID","text"),field("zone","区域代码","區域代碼","Zone","text")))));
            result.add(new GovEntry("ADMIN","CAR","公务用车 · "+CAR,"按上海时间排车。同车预约不能重叠，归还后可提交油费和过路费。","OPEN",false,
                List.of(act("gov.book","申请用车","申請用車","Reserve car",START,END,field("purpose","用车事由","用車事由","Purpose","text")))));
            result.add(new GovEntry("ADMIN","HOST","商务接待 · 礼品登记","试点标准每次最多 50,000 分。礼品填 NONE 或 KIT，审批后登记。","OPEN",false,
                List.of(act("gov.book","申请接待","申請接待","Plan reception",START,END,AMOUNT,
                    field("gift","礼品代码","禮品代碼","Gift code","text")))));
        }
        var now=clock.instant();
        for(var r:rows(a,"")) {
            boolean owner=r.seat.equals(a.assignmentId()), expired=!now.isBefore(r.end);
            String status=r.status;
            List<Action> actions=new ArrayList<>();
            if(status.equals("PENDING")&&owner) actions.add(act("gov.withdraw","撤回预约","撤回預約","Withdraw"));
            if(status.equals("PENDING")&&!owner) {
                if(!expired) actions.add(act("gov.authorize","批准安排","核准安排","Approve"));
                actions.add(act("gov.reject","驳回","駁回","Reject"));
            }
            if(owner&&status.equals("APPROVED")) {
                if(r.kind.equals("CAR")) actions.add(act("gov.returnCar","归还车辆","歸還車輛","Return car",field("km","本次行驶公里","本次行駛公里","Trip distance (km)","number")));
                if(r.kind.equals("VISIT")&&!expired&&!now.isBefore(r.start)) actions.add(act("gov.enter","登记进场","登記進場","Check in"));
                if(r.kind.equals("HOST")) actions.add(act("gov.hosted","确认接待及礼品","確認接待及禮品","Record reception"));
            }
            if(owner&&status.equals("INSIDE")) actions.add(act("gov.exit","登记离场","登記離場","Check out"));
            if(owner&&status.equals("DONE")&&!r.kind.equals("VISIT")) actions.add(act("gov.expense","提交关联报销","提交關聯報銷","File expense",AMOUNT,INVOICE));
            String desc=r.details+" · "+LocalDateTime.ofInstant(r.start,Z)+" 至 "+LocalDateTime.ofInstant(r.end,Z)+"（上海）"+
                (r.ref!=null?" · 预约号 "+r.ref+"（模拟）":"")+(r.km!=null?" · "+r.km+" km":"")+
                (r.amount>0?" · "+r.amount+" 分":"")+(r.expense!=null?" · 报销单 "+r.expense:"");
            String state=switch(status) {
                case "APPROVED" -> expired&&r.kind.equals("VISIT")?"CLOSED":"ACTIVE";
                case "INSIDE" -> "ACTIVE";
                case "REJECTED","WITHDRAWN","FILED" -> "CLOSED";
                default -> status;
            };
            result.add(new GovEntry("ADMIN",r.id,LABEL.get(r.kind)+" · "+r.seat,desc,state,!actions.isEmpty(),actions));
        }
        return result;
    }
    private static ApiError conflict(){return new ApiError(409,"CONFLICT");}
    private static ApiError deny(){return new ApiError(403,"FORBIDDEN");}
    private static Instant when(JsonNode b,String key) {
        try {return LocalDateTime.parse(Inputs.text(b,key,19)).atZone(Z).toInstant();}
        catch(DateTimeParseException e) {throw CollabService.invalid();}
    }
    private void vehicleLock() {
        if(db.query("SELECT id FROM gov_vehicle WHERE id=? AND branch='sh' FOR UPDATE",(r,n)->r.getString(1),CAR).isEmpty())throw deny();
    }
    private String create(Actor a,String kind,JsonNode b) {
        if(!applicant(a)||!LABEL.containsKey(kind))throw deny();
        var start=when(b,"start");var end=when(b,"end");var now=clock.instant();
        if(!start.isBefore(end)||!end.isAfter(now)||start.isBefore(now.minusSeconds(900))||
            end.isAfter(start.plus(Duration.ofHours(24)))||start.isAfter(now.plus(Duration.ofDays(60))))throw CollabService.invalid();
        String details,resource; int cents=0;
        if(kind.equals("VISIT")) {
            CollabService.fields(b,"id","start","end","visitor","zone");
            resource=Inputs.text(b,"zone",32);String visitor=Inputs.text(b,"visitor",20);
            if(!resource.equals("SH-LOBBY")||!Set.of("V001","V002").contains(visitor))throw deny();
            details=visitor+" · "+resource;
        } else if(kind.equals("CAR")) {
            CollabService.fields(b,"id","start","end","purpose");
            resource=CAR;details=resource+" · "+Inputs.text(b,"purpose",96);
            vehicleLock();
            if(db.queryForObject("""
                SELECT count(*) FROM gov_booking WHERE kind='CAR' AND resource_id=? AND status IN ('PENDING','APPROVED')
                AND start_at<? AND end_at>?
                """,Integer.class,CAR,end,start)>0)throw conflict();
        } else {
            CollabService.fields(b,"id","start","end","amountCents","gift");
            resource=Inputs.text(b,"gift",12);
            if(!Set.of("KIT","NONE").contains(resource))throw deny();
            cents=Inputs.number(b,"amountCents",1,50000);details="礼品 "+resource;
        }
        String id=UUID.randomUUID().toString();
        if(db.update("""
            INSERT INTO gov_booking(id,seat,person_id,emp_no,dept_id,manager_person,manager_emp,manager,kind,
                                    resource_id,start_at,end_at,details,amount_cents,status)
            SELECT ?,?,?,?,?,p.id,p.emp_no,m.id,?,?,?,?,?,?,'PENDING'
              FROM oa_assignment m JOIN oa_person p ON p.id=m.person_id
             WHERE m.active AND p.active AND m.id=? AND m.dept_id=? AND m.role_code='MANAGER' AND p.id<>?
            """,id,a.assignmentId(),a.personId(),a.empNo(),a.deptId(),kind,resource,start,end,details,cents,
              a.managerId(),a.deptId(),a.personId())!=1)throw deny();
        return id;
    }
    Object command(Actor a,String action,String id,JsonNode b) {
        String next;
        if(action.equals("gov.book")) {
            id=create(a,id,b); next="PENDING";
        } else {
            var r=rows(a,id).stream().findFirst().orElseThrow(Administration::deny);
            boolean owner=r.seat.equals(a.assignmentId());
            Instant now=clock.instant();String ref=r.ref, expense=r.expense;Integer km=r.km;
            if(!Set.of("gov.returnCar","gov.expense").contains(action))CollabService.fields(b,"id");
            switch(action) {
                case "gov.withdraw" -> {
                    if(!owner)throw deny();
                    if(!r.status.equals("PENDING"))throw conflict();
                    next="WITHDRAWN";
                }
                case "gov.authorize","gov.reject" -> {
                    if(owner||!r.manager.equals(a.assignmentId()))throw deny();
                    if(!r.status.equals("PENDING"))throw conflict();
                    next=action.equals("gov.reject")?"REJECTED":"APPROVED";
                    if(next.equals("APPROVED")) {
                        if(!now.isBefore(r.end))throw conflict();
                        if(r.kind.equals("VISIT")) ref="DEMO-"+UUID.randomUUID().toString().substring(0,8);
                    }
                }
                case "gov.enter","gov.exit","gov.hosted","gov.returnCar" -> {
                    if(!owner)throw deny();
                    if(!r.status.equals(action.equals("gov.exit")?"INSIDE":"APPROVED")||now.isBefore(r.start))throw conflict();
                    next="DONE";
                    switch(action) {
                        case "gov.enter" -> {
                            if(!"VISIT".equals(r.kind)||ref==null||!now.isBefore(r.end))throw deny();
                            next="INSIDE";
                        }
                        case "gov.exit" -> { if(!"VISIT".equals(r.kind))throw deny(); }
                        case "gov.hosted" -> { if(!"HOST".equals(r.kind))throw deny(); }
                        case "gov.returnCar" -> {
                            CollabService.fields(b,"id","km");
                            if(!"CAR".equals(r.kind))throw deny();
                            km=Inputs.number(b,"km",0,2500);
                            vehicleLock();
                            db.update("UPDATE gov_vehicle SET odometer=odometer+? WHERE id=?",km,CAR);
                        }
                    }
                }
                case "gov.expense" -> {
                    CollabService.fields(b,"id","amountCents","invoiceNo");
                    if(!owner||r.kind.equals("VISIT"))throw deny();
                    if(!r.status.equals("DONE")||expense!=null)throw conflict();
                    int amount=Inputs.number(b,"amountCents",1,r.kind.equals("CAR")?100000:r.amount);
                    var data=JsonNodeFactory.instance.objectNode().put("title",LABEL.get(r.kind)+" "+id)
                        .put("amountCents",amount).put("invoiceNo",Inputs.text(b,"invoiceNo",64));
                    var filed=(Map<?,?>)finance.command(a,"finance.expense",data);
                    expense=(String)filed.get("id"); next="FILED";
                }
                default -> throw new ApiError(400,"UNKNOWN_ACTION");
            }
            if(db.update("UPDATE gov_booking SET status=?,entry_ref=?,km=?,expense_id=? WHERE id=? AND status=?",
                next,ref,km,expense,id,r.status)!=1)throw conflict();
        }
        db.update("INSERT INTO gov_step VALUES(?,?,?,?)",id,next,clock.instant(),a.assignmentId());
        return Map.of("id",id);
    }
}
