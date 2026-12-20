-- An immutable worker/department and reporting line are fixed on each individual request.
-- Batch submission shares a batch_id but never an approval or a compensation entry.
CREATE TABLE IF NOT EXISTS ot_request (
    id VARCHAR(96) PRIMARY KEY,
    batch_id VARCHAR(96),
    person_id VARCHAR(96) NOT NULL REFERENCES time_account(person_id),
    assignment_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    emp_no VARCHAR(96) NOT NULL,
    worker_name VARCHAR(96) NOT NULL,
    worker_role VARCHAR(16) NOT NULL CHECK (worker_role IN ('EMPLOYEE','MANAGER')),
    dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id),
    dept_name VARCHAR(96) NOT NULL,
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL,
    manager_id VARCHAR(96) REFERENCES oa_assignment(id),
    manager_person VARCHAR(96) REFERENCES oa_person(id),
    manager_emp_no VARCHAR(96),
    director_id VARCHAR(96) REFERENCES oa_assignment(id),
    director_person VARCHAR(96) REFERENCES oa_person(id),
    director_emp_no VARCHAR(96),
    director_dept VARCHAR(96) REFERENCES oa_dept(id),
    mode VARCHAR(16) NOT NULL CHECK (mode IN ('PLAN','EMERGENCY','BATCH')),
    reason VARCHAR(500) NOT NULL,
    source_id VARCHAR(96),
    start_at TIMESTAMP WITH TIME ZONE NOT NULL,
    end_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    requested_minutes INTEGER NOT NULL CHECK (requested_minutes>0),
    verified_minutes INTEGER NOT NULL DEFAULT 0,
    can_comp BOOLEAN NOT NULL,
    can_pay BOOLEAN NOT NULL,
    plan_flags VARCHAR(256) NOT NULL,
    check_flags VARCHAR(256) NOT NULL DEFAULT '',
    stage VARCHAR(16) NOT NULL CHECK (stage IN (
        'PENDING','WAIT_VERIFY','REVIEW','READY','COMP','PAY','VOID','REJECTED','WITHDRAWN')),
    progress VARCHAR(16) NOT NULL CHECK (progress IN ('MANAGER','DIRECTOR')),
    manager_vote VARCHAR(8) CHECK (manager_vote IN ('APPROVE','REJECT')),
    manager_at TIMESTAMP WITH TIME ZONE,
    director_vote VARCHAR(8) CHECK (director_vote IN ('APPROVE','REJECT')),
    director_at TIMESTAMP WITH TIME ZONE,
    withdrawn_by VARCHAR(96) REFERENCES oa_assignment(id),
    withdrawn_at TIMESTAMP WITH TIME ZONE,
    reviewer_id VARCHAR(96) REFERENCES oa_assignment(id),
    reviewer_person VARCHAR(96) REFERENCES oa_person(id),
    reviewer_emp_no VARCHAR(96),
    review_reason VARCHAR(500),
    review_decision VARCHAR(8) CHECK (review_decision IN ('ACCEPT','VOID')),
    reviewed_at TIMESTAMP WITH TIME ZONE,
    CHECK (end_at > start_at AND verified_minutes BETWEEN 0 AND requested_minutes),
    CHECK (stage NOT IN ('READY','COMP','PAY') OR verified_minutes>0),
    CHECK (mode<>'BATCH' OR (manager_id IS NOT NULL AND batch_id IS NOT NULL AND director_id IS NOT NULL)),
    CHECK ((mode='EMERGENCY' AND source_id IS NOT NULL) OR (mode<>'EMERGENCY' AND source_id IS NULL)),
    CHECK ((progress='MANAGER' AND manager_id IS NOT NULL) OR (progress='DIRECTOR' AND director_id IS NOT NULL)),
    CHECK (manager_person IS NULL OR manager_person<>person_id),
    CHECK (director_person IS NULL OR (director_person<>person_id AND
           (manager_person IS NULL OR manager_person<>director_person))),
    CHECK (reviewer_person IS NULL OR (reviewer_person<>person_id
           AND (manager_person IS NULL OR manager_person<>reviewer_person)
           AND (director_person IS NULL OR director_person<>reviewer_person)))
);
CREATE INDEX IF NOT EXISTS ot_worker ON ot_request(assignment_id,created_at);
CREATE INDEX IF NOT EXISTS ot_manager ON ot_request(manager_id,created_at);
CREATE INDEX IF NOT EXISTS ot_director ON ot_request(director_id,created_at);
CREATE INDEX IF NOT EXISTS ot_due ON ot_request(stage,end_at,id);
CREATE INDEX IF NOT EXISTS ot_review_queue ON ot_request(entity_id,branch_id,stage,created_at);
CREATE INDEX IF NOT EXISTS ot_by_batch ON ot_request(batch_id);

-- A shared incident may have multiple participants. Changing seats cannot refresh one person's claim.
CREATE TABLE IF NOT EXISTS ot_source_hold (
    person_id VARCHAR(96) NOT NULL REFERENCES time_account(person_id),
    source_id VARCHAR(96) NOT NULL,
    request_id VARCHAR(96) NOT NULL UNIQUE REFERENCES ot_request(id),
    PRIMARY KEY(person_id,source_id)
);

CREATE TABLE IF NOT EXISTS ot_reviewer (
    assignment_id VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id),
    person_id VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    emp_no VARCHAR(96) NOT NULL,
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL,
    dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id)
);

-- Re-reading missing punches must not erase the first exception or its observed duration.
CREATE TABLE IF NOT EXISTS ot_check_history (
    id VARCHAR(96) PRIMARY KEY,
    request_id VARCHAR(96) NOT NULL REFERENCES ot_request(id),
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    checked_by VARCHAR(96) REFERENCES oa_assignment(id),
    observed_minutes INTEGER NOT NULL CHECK (observed_minutes>=0),
    flags VARCHAR(256) NOT NULL
);
CREATE INDEX IF NOT EXISTS ot_check_request ON ot_check_history(request_id,checked_at);
