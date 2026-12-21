package com.group.oa;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.Clock;
import java.util.*;

import static com.group.oa.GovEntry.*;
import static com.group.oa.PeopleGovernance.*;

/** Shanghai pilot custody register. A transfer moves equipment only, never account permissions. */
final class PeopleAssets {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final Directory directory;
    private final Clock clock;
    private final CollabService collab;

    PeopleAssets(JdbcTemplate db, Directory directory, Clock clock, CollabService collab) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
        this.directory = directory;
        this.clock = clock;
        this.collab = collab;
    }

    private static final Map<String,String> PILOT_SITES = Map.of("A","SH-A03","B","SH-B08");

    // Upgrade existing pilot databases once. Never recreate a revoked mapping on startup.
    static void seedSites(JdbcTemplate db) {
        if (db.queryForObject("SELECT COUNT(*) FROM oa_seed WHERE revision='asset-sites-01'",Integer.class)!=0) return;
        PILOT_SITES.forEach((dept,site) -> db.update("""
            INSERT INTO people_asset_site(entity_id,branch_id,dept_id,site)
            SELECT d.entity_id,d.branch_id,d.id,? FROM oa_dept d
             WHERE d.entity_id='e1' AND d.branch_id='sh' AND d.id=?
               AND NOT EXISTS (SELECT 1 FROM people_asset_site s WHERE s.dept_id=d.id)
            """,site,dept));
        db.update("INSERT INTO oa_seed VALUES ('asset-sites-01')");
    }

    private record Destination(String seat, String dept, String name, String site) {}
    private record Access(Set<String> sites, Optional<Destination> alternate) {}
    private static final Access NO_ACCESS = new Access(Set.of(),Optional.empty());

    // Keep stock local to the active seat. Other assignments can only supply a unique move target.
    private Access access(Actor worker, boolean lock) {
        var rows = db.query("""
            SELECT a.id,d.id,d.dept_name,s.site FROM people_asset_site s
              JOIN oa_dept d ON d.id=s.dept_id AND d.entity_id=s.entity_id AND d.branch_id=s.branch_id
              JOIN oa_assignment a ON a.dept_id=d.id JOIN oa_person p ON p.id=a.person_id
             WHERE s.entity_id='e1' AND s.branch_id='sh' AND p.id=? AND p.emp_no=?
               AND a.role_code='EMPLOYEE' AND a.active AND p.active
             ORDER BY s.dept_id,s.site,a.id
            """ + (lock ? " FOR UPDATE" : ""),
            (r,n) -> new Destination(r.getString(1),r.getString(2),r.getString(3),r.getString(4)),
            worker.personId(),worker.empNo());
        Set<String> sites = new HashSet<>();
        List<Destination> others = new ArrayList<>();
        for (Destination row : rows) {
            if (!row.dept().equals(worker.deptId())) others.add(row);
            else if (row.seat().equals(worker.assignmentId())) sites.add(row.site());
        }
        return new Access(sites,others.size()==1 ? Optional.of(others.get(0)) : Optional.empty());
    }

    void seed() {
        for (String site : PILOT_SITES.values()) {
            db.update("INSERT INTO collab_route VALUES (?,'EQUIPMENT',?,'mb')",site,site+"-IT-EQUIPMENT");
        }
        String[] items = {"办公笔记本","会议投影仪","移动扩展坞","办公显示器"};
        Actor keeper = directory.require("dir"), worker = directory.require("a1");
        for (int i = 0; i < items.length; i++) {
            String id = "WMS-00" + (i+1);
            db.update("INSERT INTO people_receipt VALUES (?,'e1','sh',?,?,?,?)",id,
                PILOT_SITES.get(i >= 2 ? "B" : "A"), "SN-SH-00"+(i+1), items[i], clock.instant().minusSeconds(3600));
            if (i != 2) card(keeper,id);
        }
        claim(worker,asset("FA-001"),access(worker,true));
        issue(keeper, asset("FA-001"));
    }

    private record Asset(String id, String name, String serial, String site, String state, String person,
                         String empNo, String seat, String dept, String target, String ticket, boolean repairing) {
        boolean mine(Actor a) {
            return a.assignmentId().equals(seat) && a.personId().equals(person)
                && a.empNo().equals(empNo) && a.deptId().equals(dept);
        }
    }
    private static final String QUERY = """
        SELECT a.id,r.item_name,r.serial_no,a.site,a.state,a.person_id,a.emp_no,a.assignment_id,
            a.dept_id,a.target_id,a.repair_id,i.state AS incident_state FROM people_asset a
          JOIN people_receipt r ON a.receipt_id=r.id
          LEFT JOIN collab_ticket t ON t.id=a.repair_id
          LEFT JOIN collab_incident i ON i.id=t.incident_id
         WHERE r.entity_id='e1' AND r.branch_id='sh'
        """;
    private static final RowMapper<Asset> ROW = (rs,n) -> new Asset(rs.getString(1),rs.getString(2),
        rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
        rs.getString(9),rs.getString(10),rs.getString(11),rs.getString(11)!=null && !"RESOLVED".equals(rs.getString(12)));

    private Asset asset(String id) {
        return db.query(QUERY + " AND a.id=?", ROW, id).stream().findFirst().orElseThrow(PeopleGovernance::denied);
    }

    private void event(Actor actor, Asset a, String action) {
        db.update("""
            INSERT INTO people_asset_event(id,asset_id,actor_id,action_code,occurred_at,person_id,emp_no,
                assignment_id,site,repair_id) VALUES (?,?,?,?,?,?,?,?,?,?)
            """,UUID.randomUUID().toString(),a.id(),actor.assignmentId(),action,clock.instant(),
            a.person(),a.empNo(),a.seat(),a.site(),a.ticket());
    }

    private String card(Actor keeper, String receipt) {
        String location = db.queryForList("""
            SELECT site FROM people_receipt WHERE id=? AND entity_id='e1' AND branch_id='sh'
                AND accepted_at<=? FOR UPDATE
            """,String.class,receipt,clock.instant()).stream().findFirst().orElseThrow(PeopleGovernance::denied);
        if (!db.queryForList("SELECT id FROM people_asset WHERE receipt_id=?",String.class,receipt).isEmpty())
            throw conflict();
        String id = receipt.startsWith("WMS-") ? "FA-" + receipt.substring(4) : "FA-" + UUID.randomUUID();
        db.update("INSERT INTO people_asset(id,receipt_id,site,state) VALUES (?,?,?,'STOCK')",id,receipt,location);
        event(keeper,asset(id),"CARD");
        return id;
    }

    private void claim(Actor a, Asset item, Access grants) {
        if (!grants.sites().contains(item.site())) throw denied();
        changed(db.update("""
            UPDATE people_asset SET person_id=?,emp_no=?,assignment_id=?,dept_id=?,state='REQUESTED'
             WHERE id=? AND state='STOCK'
            """,a.personId(),a.empNo(),a.assignmentId(),a.deptId(),item.id()));
        event(a,asset(item.id()),"CLAIM");
    }

    private Access holder(Asset item) {
        if (item.seat() == null) throw conflict();
        Actor owner = directory.require(item.seat());
        if (!item.mine(owner) || !"EMPLOYEE".equals(owner.role())) throw denied();
        Access grants = access(owner,true);
        if (!grants.sites().contains(item.site())) throw denied();
        return grants;
    }

    private void issue(Actor keeper, Asset item) {
        holder(item);
        changed(db.update("UPDATE people_asset SET state='HELD' WHERE id=? AND state='REQUESTED'",item.id()));
        event(keeper,item,"ISSUE");
    }

    private void transfer(Actor a, Asset item, Access grants) {
        Destination to = grants.alternate().orElseThrow(PeopleGovernance::denied);
        changed(db.update("UPDATE people_asset SET state='MOVING',target_id=? WHERE id=? AND state='HELD'",
            to.seat(),item.id()));
        event(a,item,"TRANSFER");
    }

    private void move(Actor keeper, Asset item) {
        Destination target = holder(item).alternate().filter(t -> t.seat().equals(item.target()))
            .orElseThrow(PeopleGovernance::denied);
        changed(db.update("""
            UPDATE people_asset SET state='HELD',target_id=NULL,assignment_id=?,dept_id=?,site=?,repair_id=NULL
             WHERE id=? AND state='MOVING' AND target_id=?
            """,target.seat(),target.dept(),target.site(),item.id(),target.seat()));
        event(keeper,asset(item.id()),"MOVE");
    }

    private void repair(Actor a, Asset item) {
        var request = JsonNodeFactory.instance.objectNode().put("site",item.site()).put("category","EQUIPMENT");
        var response = (Map<?,?>) collab.command(a,"collab.ticket",request);
        changed(db.update("UPDATE people_asset SET repair_id=? WHERE id=? AND state='HELD'",
            response.get("id"),item.id()));
        event(a,asset(item.id()),"REPAIR");
    }

    private void release(Actor actor, Asset item, String action) {
        // A returned item under repair no longer belongs to the employee. Do not reissue it yet.
        changed(db.update("""
            UPDATE people_asset SET state=?,person_id=NULL,emp_no=NULL,assignment_id=NULL,dept_id=NULL,
                target_id=NULL,repair_id=? WHERE id=? AND state=?
            """,item.repairing() ? "REPAIR" : "STOCK",item.repairing() ? item.ticket() : null,item.id(),item.state()));
        event(actor,item,action);
    }

    void recall(Actor hr, String person) {
        List<String> ids = db.queryForList("""
            SELECT id FROM people_asset WHERE person_id=? ORDER BY id FOR UPDATE
            """,String.class,person);
        for (String id : ids) {
            Asset item = asset(id);
            if ("REQUESTED".equals(item.state())) release(hr,item,"CANCEL");
            else if (!"RETURNING".equals(item.state())) {
                changed(db.update("UPDATE people_asset SET state='RETURNING',target_id=NULL WHERE id=? AND person_id=?",
                    id,person));
                event(hr,item,"RECALL");
            }
        }
    }

    private List<Action> actions(Actor actor, boolean keeper, Asset item, Access grants) {
        if (keeper) return switch (item.state()) {
            case "REQUESTED" -> List.of(act("people.issue","确认交付","確認交付","Confirm handover"),
                act("people.decline","驳回领用","駁回領用","Decline request"));
            case "MOVING" -> List.of(act("people.move","确认随岗调拨","確認隨崗調撥","Confirm transfer"),
                act("people.decline","驳回调拨","駁回調撥","Decline transfer"));
            case "RETURNING" -> List.of(act("people.accept","验收实物归还","驗收實物歸還","Accept physical return"));
            case "REPAIR" -> item.repairing() ? List.of() :
                List.of(act("people.restock","确认修复入库","確認修復入庫","Restock after repair"));
            default -> List.of();
        };
        if ("STOCK".equals(item.state()) && grants.sites().contains(item.site()))
            return List.of(act("people.claim","申请领用","申請領用","Request item"));
        if (!item.mine(actor) || !item.state().equals("HELD")) return List.of();
        List<Action> actions = new ArrayList<>();
        actions.add(act("people.returnAsset","申请归还","申請歸還","Request return"));
        if (!item.repairing() && grants.sites().contains(item.site())) {
            actions.add(act("people.repair","报修并建单","報修並建單","Report equipment issue"));
            grants.alternate().ifPresent(to -> actions.add(act("people.transfer","申请调往 " + to.name(),
                "申請調往 " + to.name(),"Request transfer to " + to.name())));
        }
        return actions;
    }

    List<GovEntry> view(Actor actor, boolean keeper) {
        List<GovEntry> output = new ArrayList<>();
        if (keeper) output.addAll(db.query("""
            SELECT d.id,d.dept_name FROM oa_dept d
             WHERE d.entity_id='e1' AND d.branch_id='sh'
               AND EXISTS (SELECT 1 FROM oa_assignment a JOIN oa_person p ON p.id=a.person_id
                            WHERE a.dept_id=d.id AND a.active AND p.active AND a.role_code='EMPLOYEE')
               AND NOT EXISTS (SELECT 1 FROM people_asset_site s
                                WHERE s.dept_id=d.id AND s.entity_id=d.entity_id AND s.branch_id=d.branch_id)
             ORDER BY d.id FETCH FIRST 20 ROWS ONLY
            """, (rs,n) -> new GovEntry("ASSET","SITE-MISSING-"+rs.getString(1),
            rs.getString(2)+" · 未配置资产站点","请核对部门与站点的对应关系。未分配站点时，员工无法查看或领用库存。",
            "BLOCKED",false,List.of())));
        if (keeper) output.addAll(db.query("""
            SELECT id,item_name,site,serial_no FROM people_receipt r WHERE entity_id='e1' AND branch_id='sh'
                AND accepted_at<=? AND NOT EXISTS (SELECT 1 FROM people_asset a WHERE a.receipt_id=r.id)
            ORDER BY id
            """, (rs,n) -> new GovEntry("ASSET",rs.getString(1),rs.getString(2) + " · 到货已验收",
            rs.getString(1) + " · " + rs.getString(3) + " · " + rs.getString(4) + " · 法人 e1",
            "OPEN",true,List.of(act("people.card","凭验收单建卡","憑驗收單建卡","Register accepted item"))),
            clock.instant()));
        Access grants = keeper ? NO_ACCESS : access(actor,false);
        String stock = grants.sites().isEmpty() ? "" : " OR (a.state='STOCK' AND a.site IN (:sites))";
        List<Asset> items = keeper ? db.query(QUERY + " ORDER BY a.id", ROW) :
            named.query(QUERY + """
                AND ((a.person_id=:person AND a.assignment_id=:seat AND a.emp_no=:empNo AND a.dept_id=:dept)
                """ + stock + ") ORDER BY a.id",Map.of("person",actor.personId(),"seat",actor.assignmentId(),
                "empNo",actor.empNo(),"dept",actor.deptId(),"sites",grants.sites()),ROW);
        for (Asset item : items) {
            String status = switch (item.state()) {
                case "STOCK" -> "在库";
                case "REQUESTED" -> "待交付";
                case "HELD" -> "使用中";
                case "MOVING" -> "调拨待确认";
                case "RETURNING" -> "归还待验收";
                case "REPAIR" -> item.repairing() ? "送修隔离" : "待复验入库";
                default -> throw conflict();
            };
            List<Action> buttons = actions(actor,keeper,item,grants);
            String detail = item.id() + " · " + item.serial() + " · 法人 e1 · " + item.site()
                + (item.empNo()==null ? "" : " · " + item.empNo() + " / " + item.seat())
                + (item.target()==null ? "" : " → " + item.target())
                + (item.repairing() ? " · 服务台维修中" : "");
            String state = item.state().equals("STOCK") ? "OPEN" : item.state().equals("HELD") ? "ACTIVE" : "PENDING";
            output.add(new GovEntry("ASSET",item.id(),item.name()+" · "+status,detail,state,
                keeper && !buttons.isEmpty(),buttons));
        }
        return output;
    }

    String command(Actor actor, boolean keeper, String action, String id) {
        if (keeper && action.equals("people.card")) return card(actor,id);
        // Custodians and the HR freeze follow the same person -> asset order. Recheck the hint after locking.
        Asset hint = asset(id);
        Access grants = keeper ? NO_ACCESS : access(actor,true);
        if (!keeper && !hint.mine(actor) && !(hint.state().equals("STOCK") && grants.sites().contains(hint.site())))
            throw denied();
        if (keeper && hint.person() != null)
            db.queryForObject("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,hint.person());
        db.queryForObject("SELECT id FROM people_asset WHERE id=? FOR UPDATE",String.class,id);
        Asset item = asset(id);
        if (!Objects.equals(hint.person(),item.person()) || !hint.state().equals(item.state())) throw conflict();
        if (actions(actor,keeper,item,grants).stream().noneMatch(a -> a.code().equals(action))) throw denied();
        switch (action) {
            case "people.claim" -> claim(actor,item,grants);
            case "people.issue" -> issue(actor,item);
            case "people.transfer" -> transfer(actor,item,grants);
            case "people.move" -> move(actor,item);
            case "people.repair" -> repair(actor,item);
            case "people.returnAsset" -> {
                changed(db.update("UPDATE people_asset SET state='RETURNING' WHERE id=? AND state='HELD'",id));
                event(actor,item,"RETURN");
            }
            case "people.accept" -> release(actor,item,"ACCEPT");
            case "people.restock" -> release(actor,item,"RESTOCK");
            case "people.decline" -> {
                if ("MOVING".equals(item.state())) {
                    changed(db.update("UPDATE people_asset SET state='HELD',target_id=NULL WHERE id=? AND state='MOVING'",id));
                    event(actor,item,"DECLINE_MOVE");
                } else release(actor,item,"DECLINE");
            }
            default -> throw invalid();
        }
        return id;
    }
}
