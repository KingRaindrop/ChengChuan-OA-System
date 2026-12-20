CREATE TABLE IF NOT EXISTS seal_registry (
    id varchar(64) PRIMARY KEY,
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    seal_name varchar(80) NOT NULL,
    seal_type varchar(16) NOT NULL CHECK (seal_type IN
        ('DEPARTMENT','CONTRACT','FINANCE','OFFICIAL','PERSONAL','HR','OVERSEAS')),
    state varchar(16) NOT NULL CHECK (state IN ('REGISTERED','ACTIVE','SUSPENDED','DESTROYED')),
    keeper_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    keeper_person varchar(96) NOT NULL REFERENCES oa_person(id),
    keeper_name varchar(96) NOT NULL,
    version bigint NOT NULL CHECK (version > 0),
    loan_request varchar(64) UNIQUE,
    CHECK (loan_request IS NULL OR state='ACTIVE'),
    UNIQUE(entity_id, branch_id, dept_id, seal_name)
);

-- A proposed CREATE reserves its seal number before the registry row exists.
CREATE TABLE IF NOT EXISTS seal_change (
    id varchar(64) PRIMARY KEY,
    seal_id varchar(64) NOT NULL,
    pending_seal varchar(64) UNIQUE,
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    seal_name varchar(80) NOT NULL,
    seal_type varchar(16) NOT NULL,
    kind varchar(16) NOT NULL CHECK (kind IN ('CREATE','ACTIVATE','HANDOVER','SUSPEND','DESTROY')),
    status varchar(16) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    base_version bigint NOT NULL CHECK (base_version >= 0),
    applicant_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    applicant_person varchar(96) NOT NULL REFERENCES oa_person(id),
    applicant_name varchar(96) NOT NULL,
    reviewer_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    reviewer_person varchar(96) NOT NULL REFERENCES oa_person(id),
    target_id varchar(96) REFERENCES oa_assignment(id),
    target_person varchar(96) REFERENCES oa_person(id),
    target_name varchar(96),
    created_at timestamp with time zone NOT NULL,
    decided_at timestamp with time zone,
    CHECK (applicant_person <> reviewer_person),
    CHECK (target_person IS NULL OR (target_person <> applicant_person AND target_person <> reviewer_person)),
    CHECK ((kind IN ('CREATE','HANDOVER') AND target_id IS NOT NULL AND target_person IS NOT NULL AND target_name IS NOT NULL)
        OR (kind NOT IN ('CREATE','HANDOVER') AND target_id IS NULL AND target_person IS NULL AND target_name IS NULL)),
    CHECK ((status='PENDING' AND pending_seal IS NOT NULL AND pending_seal=seal_id AND decided_at IS NULL)
        OR (status<>'PENDING' AND pending_seal IS NULL AND decided_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS seal_change_scope ON seal_change(entity_id, branch_id, dept_id, created_at);
