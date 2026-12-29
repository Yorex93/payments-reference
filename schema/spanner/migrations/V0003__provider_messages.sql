-- Every provider callback exactly as it arrived, stored before anything reads it. It settles
-- what a provider really said, also for messages the service refused or could not read. The
-- correlation id is the one on the domain events that the message caused.
-- It quotes account numbers, so restrict who can read it like the payment tables.
CREATE TABLE IF NOT EXISTS provider_messages (
    message_id STRING(36) NOT NULL, -- UUIDv4
    path STRING(128) NOT NULL,
    body STRING(MAX) NOT NULL,
    correlation_id STRING(128) NOT NULL,
    received_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
) PRIMARY KEY (message_id),
  ROW DELETION POLICY (OLDER_THAN(received_at, INTERVAL 90 DAY));

CREATE INDEX IF NOT EXISTS idx_provider_messages_correlation
    ON provider_messages (correlation_id);
