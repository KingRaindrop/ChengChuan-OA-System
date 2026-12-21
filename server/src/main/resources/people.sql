-- Only designated, identity-bound local custodians and HR may act across departments.
CREATE TABLE IF NOT EXISTS people_operator (
    assignment_id varchar(96) PRIMARY KEY REFERENCES oa_assignment(id),
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    emp_no varchar(96) NOT NULL,
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    role_code varchar(32) NOT NULL CHECK (role_code IN ('DIRECTOR','HR')),
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL
);

-- No grant means no stock for the department. Personal custody is checked independently.
CREATE TABLE IF NOT EXISTS people_asset_site (
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    site varchar(32) NOT NULL CHECK (TRIM(site)<>''),
    PRIMARY KEY(entity_id,branch_id,dept_id,site)
);

-- Simulated accepted WMS receipts. A purchasing approval cannot create a card.
CREATE TABLE IF NOT EXISTS people_receipt (
    id varchar(96) PRIMARY KEY,
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    site varchar(32) NOT NULL,
    serial_no varchar(96) NOT NULL,
    item_name varchar(96) NOT NULL,
    accepted_at timestamp with time zone NOT NULL,
    UNIQUE(entity_id,serial_no)
);
CREATE TABLE IF NOT EXISTS people_asset (
    id varchar(96) PRIMARY KEY,
    receipt_id varchar(96) NOT NULL UNIQUE REFERENCES people_receipt(id),
    site varchar(32) NOT NULL,
    state varchar(16) NOT NULL CHECK (state IN ('STOCK','REQUESTED','HELD','MOVING','RETURNING','REPAIR')),
    person_id varchar(96) REFERENCES oa_person(id),
    emp_no varchar(96),
    assignment_id varchar(96) REFERENCES oa_assignment(id),
    dept_id varchar(96) REFERENCES oa_dept(id),
    target_id varchar(96) REFERENCES oa_assignment(id),
    repair_id varchar(64) REFERENCES collab_ticket(id),
    CHECK ((state IN ('STOCK','REPAIR') AND person_id IS NULL AND emp_no IS NULL AND assignment_id IS NULL AND dept_id IS NULL)
        OR (state NOT IN ('STOCK','REPAIR') AND person_id IS NOT NULL AND emp_no IS NOT NULL AND assignment_id IS NOT NULL AND dept_id IS NOT NULL)),
    CHECK ((state='MOVING' AND target_id IS NOT NULL AND target_id<>assignment_id)
        OR (state<>'MOVING' AND target_id IS NULL)),
    CHECK (state<>'REPAIR' OR repair_id IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS people_custody ON people_asset(person_id,id);
CREATE TABLE IF NOT EXISTS people_asset_event (
    id varchar(64) PRIMARY KEY,
    asset_id varchar(96) NOT NULL REFERENCES people_asset(id),
    actor_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    action_code varchar(32) NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    person_id varchar(96),
    emp_no varchar(96),
    assignment_id varchar(96),
    site varchar(32) NOT NULL,
    repair_id varchar(64) REFERENCES collab_ticket(id)
);

-- Immutable identity and weighting snapshots permit closure after local access is disabled.
CREATE TABLE IF NOT EXISTS people_cycle (
    id varchar(96) PRIMARY KEY,
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    emp_no varchar(96) NOT NULL,
    worker_name varchar(96) NOT NULL,
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    period_label varchar(64) NOT NULL,
    score_hundredths integer CHECK (score_hundredths BETWEEN 0 AND 10000),
    archived_at timestamp with time zone,
    archived_by varchar(96) REFERENCES oa_assignment(id),
    CHECK ((archived_at IS NULL AND archived_by IS NULL AND score_hundredths IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND score_hundredths IS NOT NULL)),
    UNIQUE(person_id,period_label)
);
CREATE TABLE IF NOT EXISTS people_score (
    id varchar(96) PRIMARY KEY,
    cycle_id varchar(96) NOT NULL REFERENCES people_cycle(id),
    worker_seat varchar(96) NOT NULL REFERENCES oa_assignment(id),
    manager_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    manager_person varchar(96) NOT NULL REFERENCES oa_person(id),
    manager_emp_no varchar(96) NOT NULL,
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    weight_pct integer NOT NULL CHECK (weight_pct BETWEEN 1 AND 99),
    rating integer CHECK (rating BETWEEN 0 AND 100),
    sealed_at timestamp with time zone,
    CHECK ((rating IS NULL AND sealed_at IS NULL) OR (rating IS NOT NULL AND sealed_at IS NOT NULL)),
    UNIQUE(cycle_id,worker_seat),
    UNIQUE(cycle_id,manager_person)
);
CREATE TABLE IF NOT EXISTS people_exit (
    id varchar(96) PRIMARY KEY,
    cycle_id varchar(96) NOT NULL UNIQUE REFERENCES people_cycle(id),
    frozen_at timestamp with time zone,
    frozen_by varchar(96) REFERENCES oa_assignment(id),
    ready_at timestamp with time zone,
    ready_by varchar(96) REFERENCES oa_assignment(id),
    CHECK ((frozen_at IS NULL AND frozen_by IS NULL) OR (frozen_at IS NOT NULL AND frozen_by IS NOT NULL)),
    CHECK ((ready_at IS NULL AND ready_by IS NULL)
        OR (ready_at IS NOT NULL AND ready_by IS NOT NULL AND frozen_at IS NOT NULL))
);
