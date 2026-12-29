-- Finds transfers that wait too long for their provider by when they were created.
ALTER INDEX idx_transfers_open ADD STORED COLUMN created_at;

-- Attempts whose provider contradicted itself. Their transfer may be finished, so
-- idx_transfers_open cannot find them. NULL keeps every other attempt out of the index, which
-- stays so small that one key range is enough.
ALTER TABLE transfer_attempts ADD COLUMN IF NOT EXISTS disputed BOOL AS (IF(state = 'DISPUTED', TRUE, NULL)) STORED;

CREATE NULL_FILTERED INDEX IF NOT EXISTS idx_transfer_attempts_disputed
    ON transfer_attempts (disputed, transfer_id);
