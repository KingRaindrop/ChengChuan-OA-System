-- Local pilot. One synthetic payroll calendar and independent departmental labour budgets.
CREATE TABLE IF NOT EXISTS ot_period (
  entity_id VARCHAR(96) PRIMARY KEY, open_month VARCHAR(7) NOT NULL,
  seat_id VARCHAR(96) NOT NULL, person_id VARCHAR(96) NOT NULL, emp_no VARCHAR(96) NOT NULL
);
CREATE TABLE IF NOT EXISTS ot_close (
  entity_id VARCHAR(96) NOT NULL, pay_month VARCHAR(7) NOT NULL,
  closed_at TIMESTAMP WITH TIME ZONE NOT NULL, closed_by VARCHAR(96) NOT NULL,
  post_count INT NOT NULL, pay_minutes INT NOT NULL, comp_minutes INT NOT NULL,
  PRIMARY KEY (entity_id,pay_month)
);
CREATE TABLE IF NOT EXISTS ot_budget (
  dept_id VARCHAR(96) PRIMARY KEY REFERENCES oa_dept(id),
  limit_min INT NOT NULL, held_min INT NOT NULL DEFAULT 0, used_min INT NOT NULL DEFAULT 0,
  CHECK (held_min>=0 AND used_min>=0 AND held_min+used_min<=limit_min)
);
CREATE TABLE IF NOT EXISTS ot_cost (
  request_id VARCHAR(96) PRIMARY KEY REFERENCES ot_request(id),
  dept_id VARCHAR(96) NOT NULL REFERENCES ot_budget(dept_id),
  reserved INT NOT NULL CHECK(reserved>0), posted INT NOT NULL DEFAULT 0,
  status VARCHAR(12) NOT NULL CHECK (status IN ('HELD','RELEASED','POSTED')),
  CHECK ((status='POSTED' AND posted BETWEEN 1 AND reserved) OR (status<>'POSTED' AND posted=0))
);
-- The single source of truth for both outputs. Composite FK discriminators protect the destinations.
CREATE TABLE IF NOT EXISTS ot_post (
  request_id VARCHAR(96) PRIMARY KEY REFERENCES ot_request(id),
  destination VARCHAR(4) NOT NULL CHECK (destination IN ('COMP','PAY')),
  person_id VARCHAR(96) NOT NULL REFERENCES time_account(person_id),
  dept_id VARCHAR(96) NOT NULL REFERENCES ot_budget(dept_id),
  minutes INT NOT NULL CHECK (minutes>0),
  work_month VARCHAR(7) NOT NULL, pay_month VARCHAR(7) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL, CHECK (pay_month>=work_month),
  UNIQUE (request_id,destination,person_id,minutes),
  UNIQUE (request_id,destination)
);
CREATE INDEX IF NOT EXISTS ot_post_month ON ot_post(pay_month,destination);
CREATE TABLE IF NOT EXISTS ot_pay_input (
  request_id VARCHAR(96) NOT NULL, line_no INT NOT NULL, work_day DATE NOT NULL,
  kind VARCHAR(16) NOT NULL, minutes INT NOT NULL CHECK(minutes>0), rate_milli INT NOT NULL CHECK(rate_milli>0),
  destination VARCHAR(4) NOT NULL DEFAULT 'PAY' CHECK(destination='PAY'),
  PRIMARY KEY(request_id,line_no),
  FOREIGN KEY(request_id,destination) REFERENCES ot_post(request_id,destination)
);
ALTER TABLE time_lot ADD COLUMN IF NOT EXISTS lot_kind VARCHAR(8) NOT NULL DEFAULT 'ANNUAL';
ALTER TABLE time_lot ADD COLUMN IF NOT EXISTS source_ot VARCHAR(96);
ALTER TABLE time_lot ADD CONSTRAINT IF NOT EXISTS time_lot_ot_source
  CHECK ((lot_kind='COMP' AND source_ot IS NOT NULL) OR (lot_kind='ANNUAL' AND source_ot IS NULL));
ALTER TABLE time_lot ADD CONSTRAINT IF NOT EXISTS time_lot_ot_once UNIQUE(source_ot);
ALTER TABLE time_lot ADD CONSTRAINT IF NOT EXISTS time_lot_ot_fk
  FOREIGN KEY (source_ot,lot_kind,person_id,granted_minutes) REFERENCES ot_post(request_id,destination,person_id,minutes);
-- Only confirmed participation in a P0, not merely reporting an issue, qualifies as evidence of assignment.
CREATE TABLE IF NOT EXISTS ot_response (
  incident_id VARCHAR(64) NOT NULL REFERENCES collab_incident(id),
  assignment_id VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
  person_id VARCHAR(96) NOT NULL REFERENCES time_account(person_id),
  start_at TIMESTAMP WITH TIME ZONE NOT NULL, end_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (incident_id,assignment_id), CHECK(start_at<end_at)
);
ALTER TABLE collab_incident ADD COLUMN IF NOT EXISTS p0 BOOLEAN NOT NULL DEFAULT FALSE;
