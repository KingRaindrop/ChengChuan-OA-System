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
        SELECT p.id, p.emp_no, p.display_name, a.id, d.id, d.dept_name, a.role_code, a.manager_id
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
    public List<Actor> demoActors() { return db.query(QUERY + " ORDER BY a.id", ROW); }
    public List<Actor> seats(String person) {
        return db.query(QUERY + " AND p.id = ? ORDER BY a.id", ROW, person);
    }
}
