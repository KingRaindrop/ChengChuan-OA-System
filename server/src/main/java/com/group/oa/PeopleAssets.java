package com.group.oa;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.util.*;

import static com.group.oa.GovEntry.*;
import static com.group.oa.PeopleGovernance.*;

/** Shanghai pilot custody register. A transfer moves equipment only, never account permissions. */
final class PeopleAssets {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;
    private final CollabService collab;

    PeopleAssets(JdbcTemplate db, Directory directory, Clock clock, CollabService collab) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
        this.collab = collab;
    }

    private static String site(Actor worker) {
        return switch (worker.deptId()) {
            case "A" -> "SH-A03";
            case "B" -> "SH-B08";
            default -> throw denied();
        };
    }

    void seed() {
        for (String site : List.of("SH-A03","SH-B08")) {
            db.update("INSERT INTO collab_route VALUES (?,'EQUIPMENT',?,'mb')",site,site+"-IT-EQUIPMENT");
        }
        String[] items = {"办公笔记本","会议投影仪","移动扩展坞","办公显示器"};
        Actor keeper = directory.require("dir"), worker = directory.require("a1");
        for (int i = 0; i < items.length; i++) {
            String id = "WMS-00" + (i+1);
            db.update("INSERT INTO people_receipt VALUES (?,'e1','sh',?,?,?,?)",id,
                i >= 2 ? "SH-B08" : "SH-A03", "SN-SH-00"+(i+1), items[i], clock.instant().minusSeconds(3600));
            if (i != 2) card(keeper,id);
        }
        claim(worker, asset("FA-001"));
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

    private void claim(Actor a, Asset item) {
        if (!site(a).equals(item.site())) throw denied();
        changed(db.update("""
            UPDATE people_asset SET person_id=?,emp_no=?,assignment_id=?,dept_id=?,state='REQUESTED'
             WHERE id=? AND state='STOCK'
            """,a.personId(),a.empNo(),a.assignmentId(),a.deptId(),item.id()));
        event(a,asset(item.id()),"CLAIM");
    }

    private Actor holder(Asset item) {
        if (item.seat() == null) throw conflict();
        Actor owner = directory.require(item.seat());
        if (!item.mine(owner) || !"EMPLOYEE".equals(owner.role()) || !site(owner).equals(item.site())) throw denied();
        return owner;
    }

    private void issue(Actor keeper, Asset item) {
        holder(item);
        changed(db.update("UPDATE people_asset SET state='HELD' WHERE id=? AND state='REQUESTED'",item.id()));
        event(keeper,item,"ISSUE");
    }

    private Optional<Actor> alternate(Actor a) {
        List<Actor> matches = directory.seats(a.personId()).stream().filter(b -> b.role().equals("EMPLOYEE")
            && Set.of("A","B").contains(b.deptId()) && !a.deptId().equals(b.deptId())
            && a.empNo().equals(b.empNo()) && db.queryForObject("""
               SELECT COUNT(*) FROM oa_dept WHERE id=? AND entity_id='e1' AND branch_id='sh'
               """,Integer.class,b.deptId()) == 1).toList();
        return matches.size()==1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    private void transfer(Actor a, Asset item) {
        Actor to = alternate(a).orElseThrow(PeopleGovernance::denied);
        changed(db.update("UPDATE people_asset SET state='MOVING',target_id=? WHERE id=? AND state='HELD'",
            to.assignmentId(),item.id()));
        event(a,item,"TRANSFER");
    }

    private void move(Actor keeper, Asset item) {
        Actor target = alternate(holder(item)).filter(t -> t.assignmentId().equals(item.target()))
            .orElseThrow(PeopleGovernance::denied);
        changed(db.update("""
            UPDATE people_asset SET state='HELD',target_id=NULL,assignment_id=?,dept_id=?,site=?,repair_id=NULL
             WHERE id=? AND state='MOVING' AND target_id=?
            """,target.assignmentId(),target.deptId(),site(target),item.id(),target.assignmentId()));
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

    private List<Action> actions(Actor actor, boolean keeper, Asset item) {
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
        if ("STOCK".equals(item.state()) && item.site().equals(site(actor)))
            return List.of(act("people.claim","申请领用","申請領用","Request item"));
        if (!item.mine(actor) || !item.state().equals("HELD")) return List.of();
        List<Action> actions = new ArrayList<>();
        actions.add(act("people.returnAsset","申请归还","申請歸還","Request return"));
        if (!item.repairing()) {
            actions.add(act("people.repair","报修并建单","報修並建單","Report equipment issue"));
            alternate(actor).ifPresent(to -> actions.add(act("people.transfer","申请调往 " + to.deptName(),
                "申請調往 " + to.deptName(),"Request transfer to " + to.deptName())));
        }
        return actions;
    }

    List<GovEntry> view(Actor actor, boolean keeper) {
        List<GovEntry> output = new ArrayList<>();
        if (keeper) output.addAll(db.query("""
            SELECT id,item_name,site,serial_no FROM people_receipt r WHERE entity_id='e1' AND branch_id='sh'
                AND accepted_at<=? AND NOT EXISTS (SELECT 1 FROM people_asset a WHERE a.receipt_id=r.id)
            ORDER BY id
            """, (rs,n) -> new GovEntry("ASSET",rs.getString(1),rs.getString(2) + " · 到货已验收",
            rs.getString(1) + " · " + rs.getString(3) + " · " + rs.getString(4) + " · 法人 e1",
            "OPEN",true,List.of(act("people.card","凭验收单建卡","憑驗收單建卡","Register accepted item"))),
            clock.instant()));
        List<Asset> items = keeper ? db.query(QUERY + " ORDER BY a.id", ROW) :
            db.query(QUERY + """
                AND ((a.state='STOCK' AND a.site=?) OR (a.person_id=? AND a.assignment_id=? AND a.emp_no=?
                  AND a.dept_id=?)) ORDER BY a.id
                """, ROW,site(actor),actor.personId(),actor.assignmentId(),actor.empNo(),actor.deptId());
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
            List<Action> buttons = actions(actor,keeper,item);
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
        if (!keeper && !hint.mine(actor) && !(hint.state().equals("STOCK") && hint.site().equals(site(actor))))
            throw denied();
        if (keeper && hint.person() != null)
            db.queryForObject("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,hint.person());
        db.queryForObject("SELECT id FROM people_asset WHERE id=? FOR UPDATE",String.class,id);
        Asset item = asset(id);
        if (!Objects.equals(hint.person(),item.person()) || !hint.state().equals(item.state())) throw conflict();
        if (actions(actor,keeper,item).stream().noneMatch(a -> a.code().equals(action))) throw denied();
        switch (action) {
            case "people.claim" -> claim(actor,item);
            case "people.issue" -> issue(actor,item);
            case "people.transfer" -> transfer(actor,item);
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
