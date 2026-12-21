CREATE TABLE IF NOT EXISTS oa_person(
    id varchar(96) PRIMARY KEY,
    emp_no varchar(96) UNIQUE NOT NULL,
    display_name varchar(96) NOT NULL,
    active boolean NOT NULL DEFAULT TRUE
);
CREATE TABLE IF NOT EXISTS oa_dept(
    id varchar(96) PRIMARY KEY,
    dept_name varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    entity_id varchar(96) NOT NULL
);
CREATE TABLE IF NOT EXISTS oa_assignment(
    id varchar(96) PRIMARY KEY,
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    role_code varchar(96) NOT NULL,
    manager_id varchar(96) REFERENCES oa_assignment(id),
    active boolean NOT NULL DEFAULT TRUE
);
CREATE TABLE IF NOT EXISTS oa_demo_assignment(
    assignment_id VARCHAR(96) PRIMARY KEY,
    person_id VARCHAR(96) NOT NULL,
    emp_no VARCHAR(96) NOT NULL,
    role_code VARCHAR(96) NOT NULL,
    listed BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE IF NOT EXISTS oa_session(
    token_digest CHAR(64) PRIMARY KEY,
    assignment_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    person_id VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    emp_no VARCHAR(96) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
-- Old sessions lack the scope snapshot and must authenticate again.
ALTER TABLE oa_session ADD COLUMN IF NOT EXISTS scope_digest CHAR(64);
CREATE INDEX IF NOT EXISTS oa_session_person_expiry ON oa_session(person_id, expires_at);
CREATE TABLE IF NOT EXISTS oa_command(
    assignment_id VARCHAR(96) NOT NULL,
    emp_no VARCHAR(96) NOT NULL,
    retry_key VARCHAR(96) NOT NULL,
    signature CHAR(64) NOT NULL,
    result_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (assignment_id, emp_no, retry_key)
);
ALTER TABLE oa_command ADD COLUMN IF NOT EXISTS scope_digest CHAR(64);
CREATE TABLE IF NOT EXISTS oa_audit(
    event_id VARCHAR(64) PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    person_id VARCHAR(96), emp_no VARCHAR(96), assignment_id VARCHAR(96),
    object_id VARCHAR(96),
    outcome VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE IF NOT EXISTS oa_outbox(
    id VARCHAR(64) PRIMARY KEY REFERENCES oa_audit(event_id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE
);
CREATE TABLE IF NOT EXISTS oa_seed(revision VARCHAR(32) PRIMARY KEY);
