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
