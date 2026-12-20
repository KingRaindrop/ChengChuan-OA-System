-- Starts with the first proposal, even before a seal has been registered.
CREATE TABLE IF NOT EXISTS seal_head (
    seal_id VARCHAR(96) PRIMARY KEY,
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL,
    last_no BIGINT NOT NULL CHECK (last_no >= 0),
    last_hash CHAR(64) NOT NULL
);
CREATE TABLE IF NOT EXISTS seal_event (
    seal_id VARCHAR(96) NOT NULL REFERENCES seal_head(seal_id),
    seq_no BIGINT NOT NULL CHECK (seq_no > 0),
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL,
    occurred_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    emp_no VARCHAR(96) NOT NULL,
    assignment_id VARCHAR(96) NOT NULL,
    person_id VARCHAR(96) NOT NULL,
    event_code VARCHAR(64) NOT NULL,
    object_id VARCHAR(96) NOT NULL,
    detail VARCHAR(1024) NOT NULL,
    prev_hash CHAR(64) NOT NULL,
    event_hash CHAR(64) NOT NULL,
    PRIMARY KEY (seal_id,seq_no)
);
CREATE INDEX IF NOT EXISTS seal_event_filter ON seal_event(entity_id,branch_id,seal_id,emp_no,occurred_at);
CREATE TABLE IF NOT EXISTS seal_auditor (
    assignment_id VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id),
    person_id VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    emp_no VARCHAR(96) NOT NULL,
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL
);
