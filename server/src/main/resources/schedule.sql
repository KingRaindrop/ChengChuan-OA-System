CREATE TABLE IF NOT EXISTS schedule_item (
    id varchar(64) PRIMARY KEY,
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    assignment_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    event_day date NOT NULL,
    starts_at time NOT NULL,
    ends_at time NOT NULL,
    title varchar(80) NOT NULL,
    place varchar(80) NOT NULL DEFAULT '',
    CHECK (starts_at < ends_at)
);
CREATE INDEX IF NOT EXISTS schedule_item_scope
    ON schedule_item(person_id, assignment_id, dept_id, event_day, starts_at);
