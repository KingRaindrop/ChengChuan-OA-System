-- The account doubles as the per-person lock for punches and leave requests.
CREATE TABLE IF NOT EXISTS time_account (
  person_id varchar(96) PRIMARY KEY REFERENCES oa_person(id)
);

CREATE TABLE IF NOT EXISTS time_lot (
  id varchar(64) PRIMARY KEY,
  person_id varchar(96) NOT NULL REFERENCES time_account(person_id),
  valid_from date NOT NULL,
  expires_on date,
  granted_at timestamp with time zone NOT NULL,
  granted_minutes integer NOT NULL CHECK (granted_minutes > 0),
  held_minutes integer NOT NULL DEFAULT 0 CHECK (held_minutes >= 0),
  used_minutes integer NOT NULL DEFAULT 0 CHECK (used_minutes >= 0),
  CHECK (held_minutes + used_minutes <= granted_minutes),
  CHECK (expires_on IS NULL OR expires_on >= valid_from)
);
CREATE INDEX IF NOT EXISTS time_lot_fefo ON time_lot(person_id, expires_on, granted_at, id);

CREATE TABLE IF NOT EXISTS time_punch (
  id varchar(64) PRIMARY KEY,
  person_id varchar(96) NOT NULL REFERENCES time_account(person_id),
  shift_day date NOT NULL,
  shift_code varchar(16) NOT NULL,
  direction varchar(3) NOT NULL CHECK (direction IN ('IN','OUT')),
  assignment_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
  punched_at timestamp with time zone NOT NULL,
  UNIQUE (person_id, shift_day, shift_code, direction)
);

CREATE TABLE IF NOT EXISTS time_leave (
  id varchar(64) PRIMARY KEY,
  person_id varchar(96) NOT NULL REFERENCES time_account(person_id),
  assignment_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
  leave_day date NOT NULL,
  segment varchar(4) NOT NULL CHECK (segment IN ('FULL','AM','PM')),
  requested_minutes integer NOT NULL,
  policy_code varchar(32) NOT NULL,
  status varchar(16) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
  created_at timestamp with time zone NOT NULL,
  closed_at timestamp with time zone,
  closed_by varchar(96) REFERENCES oa_assignment(id),
  CHECK ((segment='AM' AND requested_minutes=180) OR
         (segment='PM' AND requested_minutes=300) OR
         (segment='FULL' AND requested_minutes=480))
);
CREATE INDEX IF NOT EXISTS time_leave_day ON time_leave(person_id, leave_day, status);

-- Immutable allocation, including after release. The parent state determines the posting.
CREATE TABLE IF NOT EXISTS time_allocation (
  leave_id varchar(64) NOT NULL REFERENCES time_leave(id),
  lot_id varchar(64) NOT NULL REFERENCES time_lot(id),
  minutes integer NOT NULL CHECK (minutes > 0),
  PRIMARY KEY (leave_id, lot_id)
);

CREATE TABLE IF NOT EXISTS time_sign (
  leave_id varchar(64) NOT NULL REFERENCES time_leave(id),
  employee_seat varchar(96) NOT NULL REFERENCES oa_assignment(id),
  employee_dept varchar(96) NOT NULL REFERENCES oa_dept(id),
  manager_seat varchar(96) NOT NULL REFERENCES oa_assignment(id),
  manager_person varchar(96) NOT NULL REFERENCES oa_person(id),
  decision varchar(8) NOT NULL DEFAULT 'PENDING'
    CHECK (decision IN ('PENDING','APPROVE','REJECT','VOID')),
  decided_at timestamp with time zone,
  PRIMARY KEY (leave_id, employee_seat),
  UNIQUE (leave_id, manager_person),
  UNIQUE (leave_id, manager_seat)
);
CREATE INDEX IF NOT EXISTS time_sign_assigned ON time_sign(manager_seat, manager_person, leave_id);
