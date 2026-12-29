-- A provider message the service refused (4xx) will not come again, and may be about money. It
-- stays in the staff queue until somebody has dealt with it: refused_at is set when the message
-- is refused and cleared when it is handled, so the index holds the open ones only.
ALTER TABLE provider_messages ADD COLUMN IF NOT EXISTS refused_status INT64;
ALTER TABLE provider_messages ADD COLUMN IF NOT EXISTS refused_at TIMESTAMP;
ALTER TABLE provider_messages ADD COLUMN IF NOT EXISTS handled_by STRING(128);
ALTER TABLE provider_messages ADD COLUMN IF NOT EXISTS handled_note STRING(256);

CREATE NULL_FILTERED INDEX IF NOT EXISTS idx_provider_messages_refused
    ON provider_messages (refused_at);
