-- Synthetic assignments and policy revisions. Effective ranges are half-open.
CREATE TABLE IF NOT EXISTS ot_profile (
    id varchar(96) PRIMARY KEY,
    assignment_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    dept_id varchar(96) NOT NULL REFERENCES oa_dept(id),
    role_code varchar(96) NOT NULL,
    country_code varchar(16) NOT NULL,
    region_code varchar(32) NOT NULL,
    zone_id varchar(64) NOT NULL,
    job_code varchar(48) NOT NULL,
    grade_code varchar(32) NOT NULL,
    work_system varchar(32) NOT NULL,
    effective_at timestamp(6) with time zone NOT NULL,
    expires_at timestamp(6) with time zone,
    CHECK (expires_at IS NULL OR effective_at < expires_at),
    UNIQUE(assignment_id,effective_at)
);

CREATE TABLE IF NOT EXISTS ot_policy (
    id varchar(96) PRIMARY KEY,
    entity_id varchar(96) NOT NULL,
    branch_id varchar(96) NOT NULL,
    country_code varchar(16) NOT NULL,
    region_code varchar(32) NOT NULL,
    zone_id varchar(64) NOT NULL,
    job_code varchar(48) NOT NULL,
    grade_code varchar(32) NOT NULL,
    work_system varchar(32) NOT NULL,
    valid_from date NOT NULL,
    valid_until date,
    calendar_rev varchar(64) NOT NULL,
    day_cap integer NOT NULL CHECK (day_cap>0),
    week_cap integer NOT NULL CHECK (week_cap>0),
    month_cap integer NOT NULL CHECK (month_cap>0),
    work_rate integer NOT NULL CHECK (work_rate>0),
    rest_rate integer NOT NULL CHECK (rest_rate>0),
    holiday_rate integer NOT NULL CHECK (holiday_rate>0),
    pay_only boolean NOT NULL,
    CHECK (valid_until IS NULL OR valid_from < valid_until)
);

-- One admission rule for each policy revision (already scoped to a job and grade).
-- The minimum governs an application as a whole. It never changes the measured time.
CREATE TABLE IF NOT EXISTS ot_policy_conditions (
    policy_id varchar(96) PRIMARY KEY REFERENCES ot_policy(id),
    application_allowed boolean NOT NULL DEFAULT TRUE,
    minimum_minutes integer NOT NULL DEFAULT 1 CHECK (minimum_minutes BETWEEN 1 AND 720)
);
-- Concrete instants supplied by the roster avoid ambiguous wall times during DST changes.
-- An empty table means no meal deduction.
CREATE TABLE IF NOT EXISTS ot_policy_break (
    policy_id varchar(96) NOT NULL REFERENCES ot_policy(id),
    start_at timestamp(6) with time zone NOT NULL,
    end_at timestamp(6) with time zone NOT NULL,
    PRIMARY KEY(policy_id,start_at),
    CHECK (start_at<end_at)
);

CREATE TABLE IF NOT EXISTS ot_calendar (
    calendar_rev varchar(64) NOT NULL,
    work_day date NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('WORK','REST','HOLIDAY')),
    PRIMARY KEY(calendar_rev,work_day)
);
CREATE TABLE IF NOT EXISTS ot_work_slot (
    policy_id varchar(96) NOT NULL REFERENCES ot_policy(id),
    from_minute integer NOT NULL CHECK (from_minute>=0),
    to_minute integer NOT NULL CHECK (to_minute<=1440),
    PRIMARY KEY(policy_id,from_minute),
    CHECK (from_minute<to_minute)
);
-- Effective roster replaces the normal slots for this date. A null pair marks a free day.
CREATE TABLE IF NOT EXISTS ot_roster_day (
    profile_id varchar(96) NOT NULL REFERENCES ot_profile(id),
    work_day date NOT NULL,
    slot_no integer NOT NULL,
    start_at timestamp(6) with time zone,
    end_at timestamp(6) with time zone,
    CHECK ((start_at IS NULL AND end_at IS NULL) OR (start_at IS NOT NULL AND end_at IS NOT NULL AND start_at<end_at)),
    PRIMARY KEY(profile_id,work_day,slot_no)
);

CREATE TABLE IF NOT EXISTS ot_site_evidence (
    id varchar(96) PRIMARY KEY,
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    assignment_id varchar(96) NOT NULL REFERENCES oa_assignment(id),
    source_id varchar(96) NOT NULL,
    start_at timestamp(6) with time zone NOT NULL,
    end_at timestamp(6) with time zone NOT NULL,
    CHECK (start_at<end_at)
);
CREATE INDEX IF NOT EXISTS ot_site_scope ON ot_site_evidence(person_id,assignment_id,source_id);

-- An approved request retains the exact location, policy revision and rates used at reservation.
CREATE TABLE IF NOT EXISTS ot_slice (
    request_id varchar(96) NOT NULL REFERENCES ot_request(id),
    slice_no integer NOT NULL,
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    profile_id varchar(96) NOT NULL REFERENCES ot_profile(id),
    policy_id varchar(96) NOT NULL REFERENCES ot_policy(id),
    calendar_rev varchar(64) NOT NULL,
    zone_id varchar(64) NOT NULL,
    work_day date NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('WORK','REST','HOLIDAY')),
    rate_milli integer NOT NULL,
    day_cap integer NOT NULL,
    week_cap integer NOT NULL,
    month_cap integer NOT NULL,
    start_at timestamp(6) with time zone NOT NULL,
    end_at timestamp(6) with time zone NOT NULL,
    planned_minutes integer NOT NULL CHECK (planned_minutes>0),
    verified_minutes integer CHECK (verified_minutes>=0 AND verified_minutes<=planned_minutes),
    check_id varchar(64),
    slice_state varchar(12) NOT NULL CHECK (slice_state IN ('RESERVED','CONFIRMED','RELEASED')),
    PRIMARY KEY(request_id,slice_no),
    CHECK (start_at<end_at)
);
CREATE INDEX IF NOT EXISTS ot_slice_worker ON ot_slice(person_id,start_at,end_at);

-- Freeze the strictest minimum and the union of the applicable break windows at reservation.
CREATE TABLE IF NOT EXISTS ot_request_terms (
    request_id varchar(96) PRIMARY KEY REFERENCES ot_request(id),
    minimum_minutes integer NOT NULL CHECK (minimum_minutes BETWEEN 1 AND 720)
);
CREATE TABLE IF NOT EXISTS ot_request_break (
    request_id varchar(96) NOT NULL REFERENCES ot_request_terms(request_id),
    start_at timestamp(6) with time zone NOT NULL,
    end_at timestamp(6) with time zone NOT NULL,
    PRIMARY KEY(request_id,start_at),
    CHECK (start_at<end_at)
);

-- This is the live personal risk ledger, independent of department and payment destination.
CREATE TABLE IF NOT EXISTS ot_occupied (
    request_id varchar(96) NOT NULL REFERENCES ot_request(id),
    person_id varchar(96) NOT NULL REFERENCES oa_person(id),
    start_at timestamp(6) with time zone NOT NULL,
    end_at timestamp(6) with time zone NOT NULL,
    PRIMARY KEY(request_id,start_at),
    CHECK (start_at<end_at)
);
CREATE INDEX IF NOT EXISTS ot_person_window ON ot_occupied(person_id,start_at,end_at);

-- Retain each attempt and its original evidence, including after review or release.
CREATE TABLE IF NOT EXISTS ot_observation (
    id varchar(64) PRIMARY KEY,
    request_id varchar(96) NOT NULL REFERENCES ot_request(id),
    captured_at timestamp(6) with time zone NOT NULL,
    actual_micros bigint NOT NULL,
    covered_micros bigint NOT NULL,
    flags varchar(256) NOT NULL
);
CREATE TABLE IF NOT EXISTS ot_observed_span (
    check_id varchar(64) NOT NULL REFERENCES ot_observation(id),
    ordinal_no integer NOT NULL,
    evidence_type varchar(12) NOT NULL CHECK (evidence_type IN ('SITE','PUNCH','COVERED')),
    evidence_id varchar(96),
    end_evidence_id varchar(96),
    start_at timestamp(6) with time zone,
    end_at timestamp(6) with time zone,
    PRIMARY KEY(check_id,ordinal_no)
);

-- The first pilot saved requests before it had explicit minimums. Preserve its exact
-- one-minute behaviour once. Later missing configuration must fail closed.
INSERT INTO ot_policy_conditions(policy_id)
SELECT p.id FROM ot_policy p
WHERE p.id IN ('SH-EMPLOYEE-1','SH-MANAGER-1','SH-DIRECTOR-1','CA-EMPLOYEE-1')
  AND EXISTS (SELECT 1 FROM oa_seed WHERE revision='overtime-01')
  AND NOT EXISTS (SELECT 1 FROM oa_seed WHERE revision='ot-terms-01')
  AND NOT EXISTS (SELECT 1 FROM ot_policy_conditions c WHERE c.policy_id=p.id);
INSERT INTO ot_request_terms(request_id,minimum_minutes)
SELECT r.id,1 FROM ot_request r
WHERE EXISTS (SELECT 1 FROM oa_seed WHERE revision='overtime-01')
  AND NOT EXISTS (SELECT 1 FROM oa_seed WHERE revision='ot-terms-01')
  AND NOT EXISTS (SELECT 1 FROM ot_request_terms t WHERE t.request_id=r.id);
INSERT INTO oa_seed(revision)
SELECT 'ot-terms-01' WHERE NOT EXISTS (SELECT 1 FROM oa_seed WHERE revision='ot-terms-01');
