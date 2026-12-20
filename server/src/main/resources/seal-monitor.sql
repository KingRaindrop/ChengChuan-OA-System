CREATE TABLE IF NOT EXISTS seal_alert (
    id varchar(64) PRIMARY KEY REFERENCES oa_audit(event_id),
    request_id varchar(64) NOT NULL UNIQUE REFERENCES seal_request(id),
    seal_id varchar(64) NOT NULL REFERENCES seal_registry(id),
    event_type varchar(64) NOT NULL CHECK (event_type='SEAL_OVERDUE'),
    due_at timestamp(6) with time zone NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    CHECK (created_at >= due_at)
);
CREATE INDEX IF NOT EXISTS seal_monitor_due ON seal_request(stage, due_at, seal_id, id);
