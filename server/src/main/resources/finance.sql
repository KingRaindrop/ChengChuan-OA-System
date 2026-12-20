CREATE TABLE IF NOT EXISTS fin_budget (
    dept_id VARCHAR(96) PRIMARY KEY REFERENCES oa_dept(id),
    limit_cents BIGINT NOT NULL,
    held_cents BIGINT NOT NULL DEFAULT 0,
    used_cents BIGINT NOT NULL DEFAULT 0,
    CHECK (held_cents >= 0 AND used_cents >= 0 AND held_cents + used_cents <= limit_cents)
);

CREATE TABLE IF NOT EXISTS fin_authority (
    seat_id VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id),
    person_id VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    role_code VARCHAR(32) NOT NULL,
    purchase_cap BIGINT NOT NULL,
    expense_cap BIGINT NOT NULL
);

-- Fixed lock stripes serialize overlapping demand keys even before the first request exists.
CREATE TABLE IF NOT EXISTS fin_gate (bucket INTEGER PRIMARY KEY);

CREATE TABLE IF NOT EXISTS fin_request (
    id VARCHAR(64) PRIMARY KEY,
    kind VARCHAR(12) NOT NULL CHECK (kind IN ('PURCHASE','EXPENSE')),
    dept_id VARCHAR(96) NOT NULL REFERENCES fin_budget(dept_id),
    applicant VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    applicant_person VARCHAR(96) NOT NULL REFERENCES oa_person(id),
    title VARCHAR(80) NOT NULL,
    title_key VARCHAR(256) NOT NULL,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    project VARCHAR(48),
    invoice_tail VARCHAR(4),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    business_day DATE NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
    review_tier VARCHAR(16) NOT NULL,
    reviewer VARCHAR(96) REFERENCES oa_assignment(id),
    reviewer_person VARCHAR(96) REFERENCES oa_person(id),
    closed_at TIMESTAMP WITH TIME ZONE,
    CHECK ((kind = 'PURCHASE' AND project IS NOT NULL AND invoice_tail IS NULL)
        OR (kind = 'EXPENSE' AND project IS NULL AND invoice_tail IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS fin_project ON fin_request(project, status);
CREATE INDEX IF NOT EXISTS fin_title ON fin_request(title_key, status);
CREATE INDEX IF NOT EXISTS fin_person_day ON fin_request(applicant_person, business_day);
CREATE INDEX IF NOT EXISTS fin_applicant ON fin_request(applicant, created_at);
CREATE INDEX IF NOT EXISTS fin_reviewer ON fin_request(reviewer, created_at);

CREATE TABLE IF NOT EXISTS fin_invoice (
    invoice_key VARCHAR(64) PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL UNIQUE REFERENCES fin_request(id)
);

CREATE TABLE IF NOT EXISTS fin_entry (
    request_id VARCHAR(64) NOT NULL REFERENCES fin_request(id),
    action_code VARCHAR(12) NOT NULL CHECK (action_code IN ('HOLD','RELEASE','USE','COMMITMENT')),
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (request_id, action_code)
);
