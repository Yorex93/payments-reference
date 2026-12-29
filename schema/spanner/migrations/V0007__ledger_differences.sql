-- Payments that do not agree with the ledger. A row is open until the two agree again or staff explain it.
CREATE TABLE IF NOT EXISTS ledger_differences (
    payment_id STRING(36) NOT NULL, -- UUIDv4 of a transfer or a credit
    kind STRING(16) NOT NULL,
    what STRING(256) NOT NULL,
    found_at TIMESTAMP NOT NULL,
    open_since TIMESTAMP, -- NULL once it is closed
    settled_by STRING(128),
    settled_note STRING(256),
) PRIMARY KEY (payment_id);
CREATE NULL_FILTERED INDEX IF NOT EXISTS idx_ledger_differences_open
    ON ledger_differences (open_since);

-- How far each periodic job has come, and which instance runs it now.
CREATE TABLE IF NOT EXISTS scheduled_jobs (
    job STRING(64) NOT NULL,
    owner STRING(64), -- NULL while nobody runs it
    leased_until TIMESTAMP,
    position TIMESTAMP, -- NULL until it has finished once
) PRIMARY KEY (job);
