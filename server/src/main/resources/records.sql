-- Pilot grants bind the assignment to a specific person, employment number and domain.
CREATE TABLE IF NOT EXISTS rec_grant (
  seat_id VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id),
  person_id VARCHAR(96) NOT NULL REFERENCES oa_person(id), emp_no VARCHAR(96) NOT NULL,
  dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id), role_code VARCHAR(16) NOT NULL,
  entity_id VARCHAR(96) NOT NULL, branch_id VARCHAR(96) NOT NULL,
  clearance INT NOT NULL CHECK (clearance BETWEEN 1 AND 2),
  may_create BOOLEAN NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE TABLE IF NOT EXISTS rec_counterparty (
  entity_id VARCHAR(96) NOT NULL, party_code VARCHAR(16) NOT NULL,
  party_name VARCHAR(96) NOT NULL, approved BOOLEAN NOT NULL,
  PRIMARY KEY(entity_id,party_code)
);
CREATE TABLE IF NOT EXISTS rec_contract (
  id VARCHAR(64) PRIMARY KEY, prior_id VARCHAR(64) UNIQUE REFERENCES rec_contract(id),
  version_no INT NOT NULL CHECK (version_no>0), template_id VARCHAR(32) NOT NULL,
  owner_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  manager_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  finance_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  legal_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  entity_id VARCHAR(96) NOT NULL, branch_id VARCHAR(96) NOT NULL,
  dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id),
  party_code VARCHAR(16) NOT NULL, party_name VARCHAR(96) NOT NULL,
  total_yuan INT NOT NULL CHECK (total_yuan BETWEEN 1 AND 10000000),
  due_on DATE NOT NULL, terms VARCHAR(900) NOT NULL,
  doc_text VARCHAR(2000) NOT NULL, digest VARCHAR(64) NOT NULL,
  stage VARCHAR(16) NOT NULL CHECK (stage IN ('REVIEW','LEGAL','RETURNED','SUPERSEDED','FROZEN',
    'SEALING','ACTIVE','DONE','STOPPED')),
  manager_note VARCHAR(300), finance_note VARCHAR(300), legal_note VARCHAR(300),
  return_by VARCHAR(96) REFERENCES rec_grant(seat_id), return_note VARCHAR(300),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL, frozen_at TIMESTAMP WITH TIME ZONE,
  seal_request VARCHAR(64) UNIQUE REFERENCES seal_request(id), activated_at TIMESTAMP WITH TIME ZONE,
  accepted_yuan INT NOT NULL DEFAULT 0, paid_yuan INT NOT NULL DEFAULT 0,
  CHECK (0<=paid_yuan AND paid_yuan<=accepted_yuan AND accepted_yuan<=total_yuan),
  CHECK (stage NOT IN ('LEGAL','FROZEN','SEALING','ACTIVE','DONE') OR
    (manager_note IS NOT NULL AND finance_note IS NOT NULL)),
  CHECK (stage NOT IN ('FROZEN','SEALING','ACTIVE','DONE') OR
    (legal_note IS NOT NULL AND frozen_at IS NOT NULL)),
  CHECK (stage NOT IN ('ACTIVE','DONE') OR (seal_request IS NOT NULL AND activated_at IS NOT NULL)),
  CHECK (stage<>'DONE' OR paid_yuan=total_yuan),
  FOREIGN KEY (entity_id,party_code) REFERENCES rec_counterparty(entity_id,party_code)
);
CREATE INDEX IF NOT EXISTS rec_contract_owner ON rec_contract(owner_id,created_at);
CREATE INDEX IF NOT EXISTS rec_contract_manager ON rec_contract(manager_id,created_at);
CREATE TABLE IF NOT EXISTS rec_post (
  entity_id VARCHAR(96) NOT NULL, kind VARCHAR(16) NOT NULL CHECK (kind IN ('INSPECT','PAYMENT')),
  voucher VARCHAR(64) NOT NULL, contract_id VARCHAR(64) NOT NULL REFERENCES rec_contract(id),
  amount_yuan INT NOT NULL CHECK (amount_yuan>0),
  seat_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  posted_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY(entity_id,kind,voucher)
);
-- Issuance alone locks the per-entity row. Each addressee has an independent acknowledgement row.
CREATE TABLE IF NOT EXISTS rec_issuer (entity_id VARCHAR(96) PRIMARY KEY);
CREATE TABLE IF NOT EXISTS rec_dispatch (
  id VARCHAR(64) PRIMARY KEY, entity_id VARCHAR(96) NOT NULL REFERENCES rec_issuer(entity_id),
  branch_id VARCHAR(96) NOT NULL, dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id),
  manager_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  director_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  doc_level INT NOT NULL CHECK (doc_level BETWEEN 1 AND 2),
  title VARCHAR(80) NOT NULL, doc_text VARCHAR(1500) NOT NULL, due_on DATE NOT NULL,
  stage VARCHAR(16) NOT NULL CHECK(stage IN ('DRAFT','ISSUED','REFUSED','DONE')),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL, issued_at TIMESTAMP WITH TIME ZONE,
  issued_year INT, serial_no INT, accepted_at TIMESTAMP WITH TIME ZONE,
  CHECK ((stage IN ('DRAFT','REFUSED') AND issued_at IS NULL AND issued_year IS NULL AND serial_no IS NULL)
    OR (stage IN ('ISSUED','DONE') AND issued_at IS NOT NULL AND issued_year IS NOT NULL AND serial_no>0)),
  UNIQUE(entity_id,issued_year,serial_no)
);
CREATE TABLE IF NOT EXISTS rec_delivery (
  dispatch_id VARCHAR(64) NOT NULL REFERENCES rec_dispatch(id),
  seat_id VARCHAR(96) NOT NULL REFERENCES rec_grant(seat_id),
  received_at TIMESTAMP WITH TIME ZONE, reported_at TIMESTAMP WITH TIME ZONE,
  report_text VARCHAR(500), reminds INT NOT NULL DEFAULT 0 CHECK (reminds>=0),
  reminded_at TIMESTAMP WITH TIME ZONE,
  CHECK ((reported_at IS NULL AND report_text IS NULL) OR
    (received_at IS NOT NULL AND reported_at IS NOT NULL AND report_text IS NOT NULL)),
  PRIMARY KEY (dispatch_id,seat_id)
);
CREATE INDEX IF NOT EXISTS rec_delivery_seat ON rec_delivery(seat_id,dispatch_id);
