CREATE TABLE IF NOT EXISTS seal_request (
    id VARCHAR(64) PRIMARY KEY,
    seal_id VARCHAR(96) NOT NULL,
    seal_name VARCHAR(160) NOT NULL,
    seal_type VARCHAR(32) NOT NULL,
    seal_version BIGINT NOT NULL,
    entity_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL,
    dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id),
    dept_name VARCHAR(96) NOT NULL,
    applicant_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    applicant_person VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    applicant_name VARCHAR(96) NOT NULL,
    manager_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    manager_person VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    director_id VARCHAR(96) REFERENCES oa_assignment(id),
    director_person VARCHAR(96) REFERENCES oa_person(id),
    keeper_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    keeper_person VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    title VARCHAR(80) NOT NULL,
    source_text VARCHAR(2000) NOT NULL,
    content_digest VARCHAR(64) NOT NULL,
    snapshot_digest VARCHAR(64) NOT NULL,
    use_mode VARCHAR(16) NOT NULL CHECK (use_mode IN ('ELECTRONIC','ONSITE','LOAN')),
    copies INTEGER NOT NULL CHECK (copies BETWEEN 1 AND 5),
    purchase_id VARCHAR(64) REFERENCES fin_request(id),
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    due_at TIMESTAMP(6) WITH TIME ZONE,
    stage VARCHAR(16) NOT NULL CHECK (stage IN ('PENDING','READY','LOANED','ARCHIVED','FLAGGED','WITHDRAWN','REJECTED')),
    route VARCHAR(16) NOT NULL CHECK (route IN ('MANAGER','DIRECTOR','DONE')),
    manager_vote VARCHAR(12) CHECK (manager_vote IN ('APPROVE','REJECT')),
    director_vote VARCHAR(12) CHECK (director_vote IN ('APPROVE','REJECT')),
    approved_at TIMESTAMP(6) WITH TIME ZONE,
    expires_at TIMESTAMP(6) WITH TIME ZONE,
    permit_cipher TEXT,
    executed_at TIMESTAMP(6) WITH TIME ZONE,
    returned_at TIMESTAMP(6) WITH TIME ZONE,
    actual_count INTEGER CHECK (actual_count BETWEEN 0 AND 99),
    after_digest VARCHAR(64),
    CHECK (use_mode <> 'ELECTRONIC' OR copies=1),
    CHECK ((use_mode='LOAN' AND due_at IS NOT NULL) OR (use_mode<>'LOAN' AND due_at IS NULL)),
    CHECK ((stage='READY' AND permit_cipher IS NOT NULL AND expires_at IS NOT NULL AND approved_at IS NOT NULL)
        OR (stage<>'READY' AND permit_cipher IS NULL)),
    CHECK ((stage='PENDING' AND route<>'DONE') OR (stage<>'PENDING' AND route='DONE')),
    CHECK (applicant_person<>manager_person AND applicant_person<>keeper_person AND manager_person<>keeper_person),
    CHECK ((director_person IS NULL AND director_id IS NULL) OR
           (director_id IS NOT NULL AND director_person IS NOT NULL AND director_person<>applicant_person
            AND director_person<>manager_person AND director_person<>keeper_person))
);
CREATE INDEX IF NOT EXISTS seal_req_owner ON seal_request(applicant_id,created_at);
CREATE INDEX IF NOT EXISTS seal_req_manager ON seal_request(manager_id,created_at);
CREATE INDEX IF NOT EXISTS seal_req_director ON seal_request(director_id,created_at);
CREATE INDEX IF NOT EXISTS seal_req_keeper ON seal_request(keeper_id,stage);
CREATE INDEX IF NOT EXISTS seal_req_registry ON seal_request(seal_id,stage);

-- Synthetic before/after samples only. Production image evidence lives in an isolated encrypted vault.
CREATE TABLE IF NOT EXISTS seal_discrepancy (
    request_id VARCHAR(64) PRIMARY KEY REFERENCES seal_request(id),
    observed_text VARCHAR(2000) NOT NULL,
    actual_count INTEGER NOT NULL CHECK(actual_count BETWEEN 0 AND 99)
);
