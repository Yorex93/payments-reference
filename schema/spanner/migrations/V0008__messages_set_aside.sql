-- Outbox messages that could not be delivered and that staff gave up on, with who decided it and why.
CREATE TABLE IF NOT EXISTS outbox_set_aside (
    message_id STRING(36) NOT NULL,
    stream STRING(128) NOT NULL,
    intent JSON NOT NULL,
    committed_at TIMESTAMP NOT NULL,
    set_aside_at TIMESTAMP NOT NULL,
    set_aside_by STRING(128) NOT NULL,
    note STRING(256) NOT NULL,
) PRIMARY KEY (message_id);
