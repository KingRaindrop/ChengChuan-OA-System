CREATE TABLE IF NOT EXISTS gov_layout (
 seat VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id), team BOOLEAN NOT NULL, schedule BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS gov_policy (
 version_id VARCHAR(64) PRIMARY KEY, body VARCHAR(2000) NOT NULL, current_flag BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS gov_ack (
 seat VARCHAR(96) REFERENCES oa_assignment(id), person_id VARCHAR(96) REFERENCES oa_person(id),
 emp_no VARCHAR(96) NOT NULL, version_id VARCHAR(64) REFERENCES gov_policy(version_id),
 content_hash CHAR(64) NOT NULL, accepted_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(seat,person_id,emp_no,version_id)
);
CREATE TABLE IF NOT EXISTS gov_attempt (
 seat VARCHAR(96), person_id VARCHAR(96), emp_no VARCHAR(96), version_id VARCHAR(64), seq INTEGER,
 passed BOOLEAN NOT NULL, checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(seat,person_id,emp_no,version_id,seq),
 FOREIGN KEY(seat,person_id,emp_no,version_id) REFERENCES gov_ack(seat,person_id,emp_no,version_id)
);
CREATE TABLE IF NOT EXISTS gov_vehicle (
 id VARCHAR(32) PRIMARY KEY, branch VARCHAR(32) NOT NULL, odometer INTEGER NOT NULL CHECK(odometer>=0)
);
CREATE TABLE IF NOT EXISTS gov_booking (
 id VARCHAR(64) PRIMARY KEY, seat VARCHAR(96) NOT NULL REFERENCES oa_assignment(id), person_id VARCHAR(96) NOT NULL,
 emp_no VARCHAR(96) NOT NULL, dept_id VARCHAR(96) NOT NULL,
 manager_person VARCHAR(96) NOT NULL, manager_emp VARCHAR(96) NOT NULL,
 manager VARCHAR(96) NOT NULL REFERENCES oa_assignment(id), kind VARCHAR(16) NOT NULL, resource_id VARCHAR(32) NOT NULL,
 start_at TIMESTAMP WITH TIME ZONE NOT NULL, end_at TIMESTAMP WITH TIME ZONE NOT NULL,
 details VARCHAR(128) NOT NULL, amount_cents INT NOT NULL, status VARCHAR(16) NOT NULL, km INT,
 entry_ref VARCHAR(64), expense_id VARCHAR(64) UNIQUE REFERENCES fin_request(id), CHECK (end_at>start_at)
);
CREATE INDEX IF NOT EXISTS gov_vehicle_slot ON gov_booking(kind,resource_id,start_at,end_at);
CREATE TABLE IF NOT EXISTS gov_step (
 booking_id VARCHAR(64) REFERENCES gov_booking(id), transition VARCHAR(16), at_time TIMESTAMP WITH TIME ZONE NOT NULL,
 seat VARCHAR(96) NOT NULL REFERENCES oa_assignment(id), PRIMARY KEY(booking_id,transition)
);
CREATE TABLE IF NOT EXISTS gov_app (
 app_id VARCHAR(32) PRIMARY KEY, owner_seat VARCHAR(96) NOT NULL, owner_person VARCHAR(96) NOT NULL, owner_emp VARCHAR(96) NOT NULL,
 permitted_event VARCHAR(64) NOT NULL, allowed_fields VARCHAR(120) NOT NULL, enabled BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS gov_delivery (
 app_id VARCHAR(32) REFERENCES gov_app(app_id), event_key VARCHAR(64), payload VARCHAR(192) NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, PRIMARY KEY(app_id,event_key)
);
