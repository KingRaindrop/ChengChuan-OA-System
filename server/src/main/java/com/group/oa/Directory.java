package com.group.oa;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class Directory {
    private final JdbcTemplate db;
    public Directory(JdbcTemplate db) { this.db = db; }
    private static final String QUERY = """
        SELECT p.id, p.emp_no, p.display_name, a.id, d.id, d.dept_name, a.role_code, a.manager_id,
               d.branch_id, d.entity_id
          FROM oa_assignment a JOIN oa_person p ON p.id = a.person_id
          JOIN oa_dept d ON d.id = a.dept_id WHERE p.active AND a.active
        """;
    private static final RowMapper<Actor> ROW = (rs, i) -> new Actor(
        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8));

    public Actor require(String id) {
        return db.query(QUERY + " AND a.id = ?", ROW, id).stream().findFirst()
            .orElseThrow(() -> new ApiError(403, "FORBIDDEN"));
    }
    public List<Actor> active() { return db.query(QUERY + " AND a.role_code NOT IN ('AUDITOR','HR','FINANCE','LEGAL') ORDER BY a.id", ROW); }
    private static final String DEMO = QUERY + """
        AND EXISTS (SELECT 1 FROM oa_demo_assignment g
                    WHERE g.assignment_id=a.id AND g.person_id=p.id AND g.emp_no=p.emp_no
                    AND g.role_code=a.role_code
        """;
    record DemoSeat(Actor actor, String branch, String entity) {}

    DemoSeat demoSeat(String id, boolean existingSession) {
        return db.query(DEMO + ") AND a.id=?", (r,n) ->
            new DemoSeat(ROW.mapRow(r,n),r.getString(9),r.getString(10)), id).stream().findFirst()
            .orElseThrow(() -> existingSession ? new ApiError(401,"SESSION_EXPIRED") : new ApiError(403,"FORBIDDEN"));
    }
    public List<Actor> demoActors() { return db.query(DEMO + " AND g.listed) ORDER BY a.id", ROW); }
    public List<Actor> demoSeats(String person) {
        return db.query(DEMO + ") AND p.id=? ORDER BY a.id", ROW, person);
    }
    public List<Actor> seats(String person) {
        return db.query(QUERY + " AND p.id = ? ORDER BY a.id", ROW, person);
    }
}
