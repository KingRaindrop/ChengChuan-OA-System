CREATE TABLE IF NOT EXISTS collab_document (
    id VARCHAR(64) PRIMARY KEY,
    dept_id VARCHAR(96) NOT NULL REFERENCES oa_dept(id),
    title VARCHAR(120) NOT NULL,
    classification VARCHAR(24) NOT NULL CHECK (classification IN ('INTERNAL', 'RESTRICTED')),
    contents VARCHAR(4000) NOT NULL
);

CREATE TABLE IF NOT EXISTS collab_preview (
    id VARCHAR(64) PRIMARY KEY,
    viewer VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    document_id VARCHAR(64) NOT NULL REFERENCES collab_document(id),
    opened_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS collab_preview_viewer ON collab_preview(viewer, opened_at);

CREATE TABLE IF NOT EXISTS collab_message (
    id VARCHAR(64) PRIMARY KEY,
    sender VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    channel VARCHAR(8) NOT NULL CHECK (channel IN ('IM', 'MAIL')),
    subject VARCHAR(120) NOT NULL,
    contents VARCHAR(4000) NOT NULL,
    document_id VARCHAR(64) REFERENCES collab_document(id),
    source_id VARCHAR(64) REFERENCES collab_message(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS collab_outbox ON collab_message(sender, created_at);
CREATE TABLE IF NOT EXISTS collab_delivery (
    message_id VARCHAR(64) NOT NULL REFERENCES collab_message(id),
    recipient VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    delivery_type VARCHAR(8) NOT NULL CHECK (delivery_type IN ('TO', 'CC', 'BCC')),
    read_at TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY(message_id, recipient)
);
CREATE INDEX IF NOT EXISTS collab_inbox ON collab_delivery(recipient, read_at);

CREATE TABLE IF NOT EXISTS collab_route (
    site VARCHAR(32) NOT NULL,
    category VARCHAR(32) NOT NULL,
    queue_code VARCHAR(64) NOT NULL,
    handler VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    PRIMARY KEY(site, category)
);
CREATE TABLE IF NOT EXISTS collab_incident (
    id VARCHAR(64) PRIMARY KEY,
    site VARCHAR(32) NOT NULL,
    category VARCHAR(32) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('OPEN','PROCESSING','RESOLVED')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    FOREIGN KEY(site, category) REFERENCES collab_route(site, category)
);
CREATE INDEX IF NOT EXISTS collab_grouping ON collab_incident(site, category, created_at);
CREATE TABLE IF NOT EXISTS collab_ticket (
    id VARCHAR(64) PRIMARY KEY,
    incident_id VARCHAR(64) NOT NULL REFERENCES collab_incident(id),
    reporter VARCHAR(96) NOT NULL REFERENCES oa_assignment(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    confirmed_at TIMESTAMP WITH TIME ZONE,
    UNIQUE (incident_id, reporter)
);
CREATE INDEX IF NOT EXISTS collab_requests ON collab_ticket(reporter, created_at);

-- Only the fixed, authorised service route can receive diagnostic reports.
ALTER TABLE collab_incident ADD COLUMN IF NOT EXISTS symptom VARCHAR(128) NOT NULL DEFAULT '';
CREATE TABLE IF NOT EXISTS oa_support_duty (
    assignment_id VARCHAR(96) PRIMARY KEY REFERENCES oa_assignment(id),
    person_id VARCHAR(96) NOT NULL, emp_no VARCHAR(96) NOT NULL,
    role_code VARCHAR(96) NOT NULL, dept_id VARCHAR(96) NOT NULL,
    branch_id VARCHAR(96) NOT NULL, entity_id VARCHAR(96) NOT NULL
);
CREATE TABLE IF NOT EXISTS oa_diagnostic (
    request_id VARCHAR(64) PRIMARY KEY,
    owner_scope CHAR(64),
    entity_id VARCHAR(96), branch_id VARCHAR(96),
    area VARCHAR(24) NOT NULL, code VARCHAR(64) NOT NULL, http_status INTEGER NOT NULL,
    source VARCHAR(8) NOT NULL CHECK (source IN ('SERVER','CLIENT')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ticket_id VARCHAR(64) REFERENCES collab_ticket(id),
    reported_at TIMESTAMP WITH TIME ZONE,
    CHECK ((source='CLIENT' AND http_status=0) OR (source='SERVER' AND http_status BETWEEN 400 AND 599)),
    CHECK ((ticket_id IS NULL) = (reported_at IS NULL))
);
CREATE INDEX IF NOT EXISTS diagnostic_time ON oa_diagnostic(created_at);
CREATE INDEX IF NOT EXISTS diagnostic_reports ON oa_diagnostic(reported_at);
CREATE INDEX IF NOT EXISTS diagnostic_owner ON oa_diagnostic(owner_scope,reported_at);
CREATE INDEX IF NOT EXISTS diagnostic_ticket ON oa_diagnostic(ticket_id);
CREATE INDEX IF NOT EXISTS audit_request ON oa_audit(request_id);
