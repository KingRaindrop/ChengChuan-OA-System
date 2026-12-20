package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;

import static com.group.oa.GovEntry.*;

/** Local Shanghai pilot. Review and physical custody use snapshots that outlive login rights. */
@Service
public class PeopleGovernance {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;
    private final PeopleAssets assets;

    public PeopleGovernance(JdbcTemplate db, Directory directory, Clock clock, CollabService collab) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
        this.assets = new PeopleAssets(db, directory, clock, collab);
    }

    public void seed() {
        for (String seat : List.of("hr", "dir")) {
            Actor a = directory.require(seat);
            db.update("INSERT INTO people_operator VALUES (?,?,?,?,?,'e1','sh')",
                seat, a.personId(), a.empNo(), a.deptId(), a.role());
        }
        Actor worker = directory.require("a1");
        db.update("""
            INSERT INTO people_cycle(id,person_id,emp_no,worker_name,entity_id,branch_id,period_label)
            VALUES ('PERF-P1',?,?,?,'e1','sh','双岗季度试评')
            """, worker.personId(), worker.empNo(), worker.name());
        for (String seat : List.of("a1", "b1")) {
            Actor owner = directory.require(seat);
            if (!owner.personId().equals(worker.personId())) throw conflict();
            Actor manager = directory.require(owner.managerId());
            db.update("""
                INSERT INTO people_score(id,cycle_id,worker_seat,manager_id,manager_person,manager_emp_no,dept_id,weight_pct)
                VALUES (?,'PERF-P1',?,?,?,?,?,?)
                """, "PERF-" + owner.deptId(), seat, manager.assignmentId(), manager.personId(),
                manager.empNo(), owner.deptId(), seat.equals("a1") ? 60 : 40);
        }
        db.update("INSERT INTO people_exit(id,cycle_id) VALUES ('EXIT-P1','PERF-P1')");
        assets.seed();
    }

    static ApiError denied() { return new ApiError(403, "FORBIDDEN"); }
    static ApiError invalid() { return new ApiError(400, "INVALID_INPUT"); }
    static ApiError conflict() { return new ApiError(409, "CONFLICT"); }
    static void changed(int rows) { if (rows != 1) throw conflict(); }

    private void lockPerson(String person) {
        if (db.queryForList("SELECT id FROM oa_person WHERE id=? FOR UPDATE",String.class,person).isEmpty())
            throw denied();
    }

    private Actor current(Actor actor) {
        Actor live = directory.require(actor.assignmentId());
        if (!actor.equals(live) || db.queryForObject("""
            SELECT COUNT(*) FROM oa_dept WHERE id=? AND entity_id='e1' AND branch_id='sh'
            """, Integer.class, live.deptId()) != 1) throw denied();
        return live;
    }

    private boolean operator(Actor actor) {
        return db.queryForObject("""
            SELECT COUNT(*) FROM people_operator WHERE assignment_id=? AND person_id=? AND emp_no=?
                AND dept_id=? AND role_code=? AND entity_id='e1' AND branch_id='sh'
            """, Integer.class, actor.assignmentId(), actor.personId(), actor.empNo(),
            actor.deptId(), actor.role()) == 1;
    }

    private record Review(String id, String cycle, String name, String period, int weight, Integer rating) {}
    private List<Review> reviews(Actor a) {
        // The reviewed employee need not be active. The rating manager must still hold the original seat.
        return db.query("""
            SELECT s.id,s.cycle_id,c.worker_name,c.period_label,s.weight_pct,s.rating
              FROM people_score s JOIN people_cycle c ON c.id=s.cycle_id
              JOIN oa_assignment w ON w.id=s.worker_seat AND w.person_id=c.person_id
                AND w.manager_id=s.manager_id AND w.dept_id=s.dept_id
             WHERE s.manager_id=? AND s.manager_person=? AND s.manager_emp_no=? AND s.dept_id=?
               AND c.person_id<>? AND c.entity_id='e1' AND c.branch_id='sh' ORDER BY s.id
            """, (rs,n) -> new Review(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getInt(5), rs.getObject(6,Integer.class)),
            a.assignmentId(), a.personId(), a.empNo(), a.deptId(), a.personId());
    }

    private List<GovEntry> managerView(Actor a) {
        return reviews(a).stream().map(r -> {
            boolean open = r.rating() == null;
            return new GovEntry("PERFORMANCE", r.id(), r.name() + " · " + r.period(),
                a.deptName() + " · 权重 " + r.weight() + "% · " +
                (open ? "评分提交后锁定" : "本部门已封定 " + r.rating() + " 分"),
                open ? "OPEN" : "DONE", open,
                open ? List.of(act("people.score","评分并锁定","評分並鎖定","Submit final score",
                    field("score","评分（0–100）","評分（0–100）","Score (0–100)","number"))) : List.of());
        }).toList();
    }

    private void score(Actor manager, String id, int score) {
        if (!"MANAGER".equals(manager.role())) throw denied();
        Review r = reviews(manager).stream().filter(v -> id.equals(v.id())).findFirst()
            .orElseThrow(PeopleGovernance::denied);
        activeCycle(r.cycle());
        changed(db.update("""
            UPDATE people_score SET rating=?,sealed_at=? WHERE id=? AND cycle_id=? AND rating IS NULL
              AND manager_id=? AND manager_person=? AND manager_emp_no=? AND dept_id=?
            """, score, clock.instant(), id, r.cycle(), manager.assignmentId(), manager.personId(),
            manager.empNo(), manager.deptId()));
    }

    private void activeCycle(String id) {
        if (db.queryForList("""
            SELECT id FROM people_cycle WHERE id=? AND archived_at IS NULL AND entity_id='e1' AND branch_id='sh'
            FOR UPDATE
            """, String.class, id).isEmpty()) throw conflict();
    }

    private void archive(Actor hr, String id) {
        activeCycle(id);
        // The fixed percentages sum to 100, allowing lossless storage in hundredths of a point.
        Integer total = db.queryForObject("""
            SELECT CASE WHEN COUNT(*)=2 AND COUNT(rating)=2 AND SUM(weight_pct)=100
              THEN SUM(weight_pct*rating) END FROM people_score WHERE cycle_id=?
            """, Integer.class, id);
        if (total == null) throw conflict();
        changed(db.update("""
            UPDATE people_cycle SET score_hundredths=?, archived_at=?, archived_by=?
            WHERE id=? AND archived_at IS NULL AND person_id<>?
            """, total, clock.instant(), hr.assignmentId(), id, hr.personId()));
    }

    private record Exit(String id, String cycle, String person, String empNo, String name, String period,
                        int scores, Integer total, int held, boolean frozen, boolean ready) {
        boolean releasable() { return frozen && !ready && total != null && held == 0; }
    }
    private List<Exit> cases(Actor hr) {
        return db.query("""
            SELECT e.id,c.id,c.person_id,c.emp_no,c.worker_name,c.period_label,
                (SELECT COUNT(*) FROM people_score s WHERE s.cycle_id=c.id AND s.sealed_at IS NOT NULL),
                c.score_hundredths,(SELECT COUNT(*) FROM people_asset d WHERE d.person_id=c.person_id),
                e.frozen_at IS NOT NULL,e.ready_at IS NOT NULL
              FROM people_exit e JOIN people_cycle c ON e.cycle_id=c.id
             WHERE c.entity_id='e1' AND c.branch_id='sh' AND c.person_id<>? ORDER BY e.id
            """, (rs,n) -> new Exit(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getInt(7),rs.getObject(8,Integer.class),
                rs.getInt(9),rs.getBoolean(10),rs.getBoolean(11)),hr.personId());
    }

    private List<GovEntry> hrView(Actor hr) {
        List<GovEntry> entries = new ArrayList<>();
        for (Exit e : cases(hr)) {
            boolean archived = e.total() != null, sealable = !archived && e.scores() == 2;
            entries.add(new GovEntry("PERFORMANCE",e.cycle(),e.name() + " · " + e.period(),
                archived ? "已封存总分 " + BigDecimal.valueOf(e.total(),2).toPlainString()
                    : "经理已封定 " + e.scores() + "/2 · 双方完成后按预定权重 60% 和 40% 合成总分",
                archived ? "DONE" : sealable ? "OPEN" : "PENDING",sealable,
                sealable ? List.of(act("people.archive","加权校准并封存","加權校準並封存","Weight and archive")) : List.of()));
            String detail = !e.frozen()
                ? "仅限本地试点。输入工号将立即停用全部任职并撤销会话，操作不可撤销，须新建试点库才能重置。"
                : e.ready() ? "已标记常规终薪交接就绪。未执行支付。"
                : "全部任职已冻结 · 待验收设备 " + e.held() + " 件 · 绩效" + (archived ? "已封存" : "待封存") +
                  "。仅检查常规交接，法定支付另行处理。";
            entries.add(new GovEntry("ACCESS",e.id(),e.name() + " · " + e.empNo() + " · 离职交接",detail,
                !e.frozen() ? "OPEN" : e.ready() ? "DONE" : e.releasable() ? "PENDING" : "BLOCKED",
                e.releasable(), !e.frozen() ? List.of(act("people.freeze",
                    "不可撤销地冻结本地账号","不可撤銷地凍結本機帳號","Permanently freeze local account",
                    field("empNo","输入工号确认（新建试点库才能重置）","輸入工號確認（新建試點庫才能重設）",
                        "Confirm employee number (reset requires a new pilot database)","text")))
                    : e.releasable() ? List.of(act("people.clear","标记常规终薪交接就绪","標記常規終薪交接就緒",
                        "Mark ready for regular final payroll handoff")) : List.of()));
        }
        return entries;
    }

    private void offboard(Actor hr, String id, String confirmation) {
        Exit hint = cases(hr).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow(PeopleGovernance::denied);
        if (confirmation != null && !hint.empNo().equals(confirmation)) throw invalid();
        // A session writer locks the same person before touching an assignment or session row.
        lockPerson(hint.person());
        if (db.queryForList("SELECT id FROM people_exit WHERE id=? FOR UPDATE",String.class,id).isEmpty())
            throw conflict();
        Exit e = cases(hr).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow(PeopleGovernance::denied);
        if (!hint.person().equals(e.person()) || !hint.empNo().equals(e.empNo())) throw conflict();
        if (confirmation == null) {
            if (!e.releasable()) throw conflict();
            changed(db.update("""
                UPDATE people_exit SET ready_at=?, ready_by=? WHERE id=? AND frozen_at IS NOT NULL AND ready_at IS NULL
                  AND EXISTS (SELECT 1 FROM oa_person WHERE id=? AND emp_no=? AND NOT active)
                """, clock.instant(),hr.assignmentId(),id,e.person(),e.empNo()));
            return;
        }
        if (e.frozen()) throw conflict();
        changed(db.update("""
            UPDATE oa_person SET active=FALSE WHERE id=? AND emp_no=? AND active AND NOT EXISTS (
                SELECT 1 FROM oa_assignment a JOIN oa_dept d ON a.dept_id=d.id WHERE a.person_id=?
                AND a.active AND (a.role_code<>'EMPLOYEE' OR d.entity_id<>'e1' OR d.branch_id<>'sh'))
            """, e.person(),e.empNo(),e.person()));
        db.update("UPDATE oa_assignment SET active=FALSE WHERE person_id=? AND active",e.person());
        db.update("DELETE FROM oa_session WHERE person_id=?",e.person());
        changed(db.update("UPDATE people_exit SET frozen_at=?,frozen_by=? WHERE id=? AND frozen_at IS NULL",
            clock.instant(),hr.assignmentId(),id));
        assets.recall(hr,e.person());
    }

    public List<GovEntry> view(Actor actor) {
        Actor a = current(actor);
        return switch (a.role()) {
            case "HR" -> operator(a) ? hrView(a) : List.of();
            case "MANAGER" -> managerView(a);
            case "DIRECTOR" -> operator(a) ? assets.view(a,true) : List.of();
            case "EMPLOYEE" -> assets.view(a,false);
            default -> List.of();
        };
    }

    @Transactional
    public Object command(Actor actor, String action, JsonNode body) {
        lockPerson(actor.personId());
        Actor a = current(actor);
        String extra = switch (action) {
            case "people.score" -> "score";
            case "people.freeze" -> "empNo";
            default -> null;
        };
        if (body == null || !body.isObject() || !body.has("id") || body.size() != (extra==null ? 1 : 2)
            || (extra != null && !body.has(extra))) throw invalid();
        String id = Inputs.text(body,"id",96);
        switch (action) {
            case "people.score" -> score(a,id,Inputs.number(body,"score",0,100));
            case "people.archive","people.freeze","people.clear" -> {
                if (!"HR".equals(a.role()) || !operator(a)) throw denied();
                if (action.equals("people.archive")) archive(a,id);
                else offboard(a,id,action.equals("people.freeze") ? Inputs.text(body,"empNo",96) : null);
            }
            default -> {
                boolean keeper = "DIRECTOR".equals(a.role()) && operator(a);
                if (!keeper && !"EMPLOYEE".equals(a.role())) throw denied();
                id = assets.command(a,keeper,action,id);
            }
        }
        return Map.of("id",id);
    }
}
