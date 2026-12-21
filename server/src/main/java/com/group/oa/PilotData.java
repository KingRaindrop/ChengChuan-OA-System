package com.group.oa;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PilotData implements ApplicationRunner {
    private final JdbcTemplate db;
    private final TimeService time;
    private final FinanceService finance;
    private final CollabService collab;
    private final ScheduleService schedule;
    private final SealService seal;
    private final OvertimeRules rules;
    private final OvertimeLedger ledger;
    private final GovernanceService gov;
    PilotData(JdbcTemplate db, TimeService time, FinanceService finance, CollabService collab, ScheduleService schedule, SealService seal,
              OvertimeRules rules, OvertimeLedger ledger, GovernanceService gov) {
        this.gov = gov;
        this.rules = rules;
        this.ledger = ledger;
        this.seal = seal;
        this.schedule = schedule;
        this.db = db;
        this.time = time;
        this.finance = finance;
        this.collab = collab;
    }
    private void add(String id,String person,String dept,String role,String manager) {
        db.update("INSERT INTO oa_assignment(id,person_id,dept_id,role_code,manager_id) VALUES(?,?,?,?,?)",
            id, person, dept, role, manager);
    }
    @Transactional
    public void run(ApplicationArguments args) {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='pilot-01'", Integer.class) != 0) {
            seedCalendar();
            seedSeals();
            seedOvertime();
            seedGovernance();
            seedDemoAssignments();
            seedSupport();
            return;
        }
        db.update("INSERT INTO oa_seed VALUES('pilot-01')");
        db.update("INSERT INTO oa_dept VALUES('A','产品设计部','sh','e1'),('B','数字技术部','sh','e1'),('HQ','分部管理部','sh','e1')");
        String[] names = {"林知远", "沈清和", "江屿", "周岚", "许宁", "陆明"};
        for (int i = 0; i < names.length; i++)
            db.update("INSERT INTO oa_person(id,emp_no,display_name) VALUES(?,?,?)", "p"+(i+1), "SH0"+(1351+i), names[i]);
        add("dir","p4","HQ","DIRECTOR",null);
        add("ma","p2","A","MANAGER","dir");
        add("mb","p3","B","MANAGER","dir");
        add("a1","p1","A","EMPLOYEE","ma");
        add("b1","p1","B","EMPLOYEE","mb");
        add("a2","p5","A","EMPLOYEE","ma");
        add("b2","p6","B","EMPLOYEE","mb");
        time.seed();
        finance.seed();
        collab.seed();
        seedCalendar();
        seedSeals();
        seedOvertime();
        seedGovernance();
        seedDemoAssignments();
        seedSupport();
    }

    private void seedSupport() {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='support-01'",Integer.class)!=0) return;
        db.update("INSERT INTO oa_seed VALUES('support-01')");
        db.update("INSERT INTO collab_route VALUES ('OA-SERVICE','DIAGNOSTIC','OA-IT','mb')");
        db.update("INSERT INTO oa_support_duty VALUES ('mb','p3','SH01353','MANAGER','B','sh','e1')");
    }

    // Never infer demo access from the current directory, even during an upgrade.
    private void seedDemoAssignments() {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='demo-01'", Integer.class)!=0) return;
        db.update("INSERT INTO oa_seed VALUES('demo-01')");
        db.update("""
            INSERT INTO oa_demo_assignment(assignment_id,person_id,emp_no,role_code,listed) VALUES
            ('a1','p1','SH01351','EMPLOYEE',TRUE), ('b1','p1','SH01351','EMPLOYEE',TRUE),
            ('ma','p2','SH01352','MANAGER',TRUE), ('mb','p3','SH01353','MANAGER',TRUE),
            ('dir','p4','SH01354','DIRECTOR',TRUE), ('a2','p5','SH01355','EMPLOYEE',TRUE),
            ('b2','p6','SH01356','EMPLOYEE',TRUE), ('aud','p7','SH01357','AUDITOR',TRUE),
            ('hr','p8','SH01358','HR',TRUE), ('finance','p9','SH01359','FINANCE',TRUE),
            ('legal','p10','SH01360','LEGAL',TRUE)
            """);
    }

    private void seedGovernance() {
        PeopleAssets.seedSites(db);
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='governance-01'", Integer.class)!=0) return;
        db.update("INSERT INTO oa_seed VALUES('governance-01')");
        db.update("INSERT INTO oa_dept VALUES('FIN','财务会签','sh','e1'),('LAW','法务审修','sh','e1')");
        db.update("INSERT INTO oa_person(id,emp_no,display_name) VALUES('p9','SH01359','徐望'),('p10','SH01360','唐宁')");
        add("finance","p9","FIN","FINANCE",null);
        add("legal","p10","LAW","LEGAL",null);
        gov.seed();
    }

    private void seedOvertime() {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='overtime-01'", Integer.class)!=0) return;
        db.update("INSERT INTO oa_seed VALUES('overtime-01')");
        rules.seed();
        ledger.seed();
    }

    private void seedSeals() {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='seal-01'", Integer.class) != 0) return;
        db.update("INSERT INTO oa_seed VALUES('seal-01')");
        db.update("INSERT INTO oa_dept VALUES('AUD','印控内审','sh','e1')");
        db.update("INSERT INTO oa_person(id,emp_no,display_name) VALUES('p7','SH01357','方谨')");
        add("aud","p7","AUD","AUDITOR",null);
        db.update("INSERT INTO seal_auditor VALUES('aud','p7','SH01357','e1','sh')");
        seal.seed();
    }

    private void seedCalendar() {
        if (db.queryForObject("SELECT count(*) FROM oa_seed WHERE revision='schedule-01'", Integer.class) == 0) {
            db.update("INSERT INTO oa_seed VALUES('schedule-01')");
            schedule.seed();
        }
    }
}
