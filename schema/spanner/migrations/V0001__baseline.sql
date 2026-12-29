-- GoogleSQL schema for the payments modular monolith.
--
-- Identifiers are UUIDv4 values stored as STRING(36). Sequential integers, ULIDs, and
-- timestamp-prefixed keys are monotonic: they land on one Spanner split and hotspot it.
-- UUIDv4 spreads inserts. Do not replace these keys with a counter "for readability".
--
-- Heterogeneous payloads (destination address details, a policy_version body, a raw
-- provider callback) live in JSON columns. State-machine fields and anything a query
-- filters or sorts on stay typed columns, so a feed read does not parse JSON.
--
-- expires_at is NULL while a payment is still in flight. The archive mover, which does not
-- exist yet, is to set it once a row is safely archived and in a terminal state (COMPLETED, FUNDS_RELEASED, REJECTED, RETURNED, and the
-- equivalent inbound terminals). The ROW DELETION POLICY then drops the row once
-- expires_at is older than INTERVAL 0 DAY, which is "as soon as expires_at is in the
-- past". A NULL expires_at never matches OLDER_THAN, so an open payment cannot be
-- deleted by TTL.

CREATE TABLE payment_intents (
    intent_id STRING(36) NOT NULL, -- UUIDv4
    version INT64 NOT NULL,
    state STRING(32) NOT NULL,
    market STRING(8) NOT NULL,
    caller_id STRING(128) NOT NULL,
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    destination_details JSON NOT NULL, -- sealed Destination payload; shape differs by market
    channel STRING(32) NOT NULL,
    policy_version_body JSON NOT NULL, -- config stamp / routing bundle the caller reviewed
    route_available BOOL NOT NULL,
    transfer_id STRING(36),
    created_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP, -- quote expiry, distinct from the row-deletion expires_at below
    row_expires_at TIMESTAMP, -- populated only after the intent is CONFIRMED, EXPIRED, or CANCELLED
) PRIMARY KEY (intent_id),
  ROW DELETION POLICY (OLDER_THAN(row_expires_at, INTERVAL 0 DAY));

CREATE TABLE transfers (
    transfer_id STRING(36) NOT NULL, -- UUIDv4: non-monotonic primary key
    version INT64 NOT NULL, -- optimistic-lock token; a late provider response races a callback on this
    state STRING(32) NOT NULL,
    caller_id STRING(128) NOT NULL,
    idempotency_key STRING(128) NOT NULL,
    payment_intent_id STRING(36) NOT NULL,
    market STRING(8) NOT NULL,
    channel STRING(32) NOT NULL,
    profile STRING(32) NOT NULL, -- CUSTOMER, INTERNAL, TREASURY, RETURN
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    destination_details JSON NOT NULL,
    source_account_id STRING(128) NOT NULL,
    provider_reference STRING(64) NOT NULL, -- our reference, stable across failover attempts
    policy_version_body JSON NOT NULL,
    failure_reason STRING(256),
    next_status_check_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    -- NULL once nothing more happens by itself, so the index on it holds only open work.
    open_state STRING(32) AS (IF(state IN ('COMPLETED', 'FUNDS_RELEASED', 'REJECTED'), NULL, state)) STORED,
    update_shard INT64 AS (ABS(MOD(FARM_FINGERPRINT(transfer_id), 16))) STORED,
    expires_at TIMESTAMP, -- NULL until the transfer is terminal; then TTL may delete the row
) PRIMARY KEY (transfer_id),
  ROW DELETION POLICY (OLDER_THAN(expires_at, INTERVAL 0 DAY));

-- Attempts are children of one transfer. Interleaving puts them on the same split as the
-- parent, so "load transfer + attempts" is a local read. ON DELETE CASCADE keeps TTL of a
-- terminal transfer from leaving orphan attempts behind.
CREATE TABLE transfer_attempts (
    transfer_id STRING(36) NOT NULL,
    attempt_id STRING(36) NOT NULL, -- UUIDv4
    sequence INT64 NOT NULL,
    provider_code STRING(64) NOT NULL,
    state STRING(32) NOT NULL,
    provider_ref STRING(128), -- the scheme's reference, distinct from transfers.provider_reference
    outcome_body JSON, -- Succeeded / Accepted / Failed / Unknown payload
    raw_callback JSON, -- last provider callback or status-query body, unmodified
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
) PRIMARY KEY (transfer_id, attempt_id),
  INTERLEAVE IN PARENT transfers ON DELETE CASCADE;

CREATE TABLE transfer_reversals (
    transfer_id STRING(36) NOT NULL,
    reversal_id STRING(36) NOT NULL, -- UUIDv4
    reason STRING(256) NOT NULL,
    state STRING(32) NOT NULL,
    created_at TIMESTAMP NOT NULL,
) PRIMARY KEY (transfer_id, reversal_id),
  INTERLEAVE IN PARENT transfers ON DELETE CASCADE;

CREATE TABLE incoming_credits (
    credit_id STRING(36) NOT NULL, -- UUIDv4, not derived from the scheme reference
    version INT64 NOT NULL,
    state STRING(32) NOT NULL,
    market STRING(8) NOT NULL,
    method STRING(64) NOT NULL,
    provider STRING(64) NOT NULL,
    provider_ref STRING(128) NOT NULL,
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    payer_details JSON NOT NULL,
    destination_account_ref STRING(128) NOT NULL,
    beneficiary_account_id STRING(128),
    destination_policy JSON, -- NULL while the destination account is unknown
    policy_version_body JSON NOT NULL,
    escrow_ref STRING(128),
    acceptance_deadline TIMESTAMP,
    accepted_by STRING(128),
    raw_callback JSON, -- original scheme notification
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    open_state STRING(32) AS (IF(state IN ('CREDITED', 'RETURNED'), NULL, state)) STORED,
    update_shard INT64 AS (ABS(MOD(FARM_FINGERPRINT(credit_id), 16))) STORED,
    expires_at TIMESTAMP, -- NULL until CREDITED or RETURNED
) PRIMARY KEY (credit_id),
  ROW DELETION POLICY (OLDER_THAN(expires_at, INTERVAL 0 DAY));

CREATE TABLE credit_returns (
    credit_id STRING(36) NOT NULL,
    return_id STRING(36) NOT NULL, -- UUIDv4
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    reason STRING(256) NOT NULL,
    mechanism STRING(64),
    state STRING(32) NOT NULL,
    return_transfer_id STRING(36),
    scheme_message_type STRING(64),
    provider_ref STRING(128),
    raw_callback JSON,
    attempts INT64 NOT NULL DEFAULT (1),
    retry_at TIMESTAMP, -- set only on a FAILED return that will be tried again
    updated_at TIMESTAMP NOT NULL,
) PRIMARY KEY (credit_id, return_id),
  INTERLEAVE IN PARENT incoming_credits ON DELETE CASCADE;

-- The recipient's side of a book transfer. Written once, never updated.
CREATE TABLE internal_credits (
    credit_id STRING(36) NOT NULL, -- UUIDv4
    source_transfer_id STRING(36) NOT NULL,
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    market STRING(8) NOT NULL,
    destination_account_ref STRING(128) NOT NULL,
    credited_at TIMESTAMP NOT NULL,
    update_shard INT64 AS (ABS(MOD(FARM_FINGERPRINT(credit_id), 16))) STORED,
) PRIMARY KEY (credit_id);

-- What happened, one row per aggregate version, written in the transaction that changed the
-- state. This is the only record of state history and of why a provider was chosen, so it
-- has no deletion policy.
CREATE TABLE domain_events (
    aggregate_id STRING(36) NOT NULL,
    aggregate_version INT64 NOT NULL,
    event_id STRING(36) NOT NULL,
    type STRING(64) NOT NULL,
    schema_version INT64 NOT NULL,
    body JSON NOT NULL,
    command_id STRING(36) NOT NULL,
    command_name STRING(64) NOT NULL,
    principal_kind STRING(32) NOT NULL, -- who asked, as claimed by the request
    principal_id STRING(128) NOT NULL,
    correlation_id STRING(128) NOT NULL, -- shared by everything one request caused
    causation_id STRING(36), -- the command that led to this one
    occurred_at TIMESTAMP NOT NULL,
    committed_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
) PRIMARY KEY (aggregate_id, aggregate_version);

-- One row per committed command. It answers "did my commit happen?" after a timeout.
CREATE TABLE command_log (
    command_id STRING(36) NOT NULL,
    command_name STRING(64) NOT NULL,
    principal_kind STRING(32) NOT NULL, -- who asked, as claimed by the request
    principal_id STRING(128) NOT NULL,
    correlation_id STRING(128) NOT NULL, -- shared by everything one request caused
    causation_id STRING(36), -- the command that led to this one
    committed_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
) PRIMARY KEY (command_id),
  ROW DELETION POLICY (OLDER_THAN(committed_at, INTERVAL 90 DAY));

-- Work owed to the ledger, the read models, and the terminals. A row is deleted when it is
-- delivered. The key leads with one of 64 partitions, so commit timestamps do not all land
-- on one split, and a relay reads its partition in commit order.
CREATE TABLE outbox (
    partition_id INT64 NOT NULL,
    committed_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
    message_id STRING(36) NOT NULL,
    sequence INT64 NOT NULL, -- order within one commit
    stream STRING(64) NOT NULL, -- messages of one stream are delivered in order
    intent JSON NOT NULL,
    command_id STRING(36) NOT NULL,
    command_name STRING(64) NOT NULL,
    principal_kind STRING(32) NOT NULL, -- who asked, as claimed by the request
    principal_id STRING(128) NOT NULL,
    correlation_id STRING(128) NOT NULL, -- shared by everything one request caused
    causation_id STRING(36), -- the command that led to this one
    attempts INT64 NOT NULL,
    retry_at TIMESTAMP, -- NULL until a delivery fails
) PRIMARY KEY (partition_id, committed_at, message_id);

-- Which relay instance is working on a partition.
CREATE TABLE outbox_partitions (
    partition_id INT64 NOT NULL,
    owner STRING(64) NOT NULL,
    leased_until TIMESTAMP NOT NULL,
) PRIMARY KEY (partition_id);

-- Support view of every payment, newest state only.
CREATE TABLE payment_activity (
    activity_id STRING(36) NOT NULL,
    direction STRING(16) NOT NULL,
    market STRING(8) NOT NULL,
    state STRING(32) NOT NULL,
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    version INT64 NOT NULL,
    updated_at TIMESTAMP NOT NULL,
) PRIMARY KEY (activity_id);

-- Customer-visible feed. One outbound Transfer, IncomingCredit, or CreditReturn projects
-- one leg. An internal book transfer projects two legs (DEBIT + CREDIT) that share
-- payment_id and differ on leg. The primary key is (payment_id, leg) so a redelivery
-- upserts the same row. source_version is the aggregate version; an upsert applies only
-- when incoming_version > existing.source_version.
CREATE TABLE customer_payments (
    payment_id STRING(36) NOT NULL, -- UUIDv4 of the source aggregate (transfer id for both internal legs)
    leg STRING(16) NOT NULL, -- DEBIT or CREDIT
    customer_account_id STRING(128) NOT NULL,
    source STRING(32) NOT NULL, -- TRANSFER, INCOMING_CREDIT, CREDIT_RETURN, INTERNAL_TRANSFER
    status STRING(32) NOT NULL, -- customer-facing; UNKNOWN is never stored here
    amount_minor INT64 NOT NULL,
    currency STRING(8) NOT NULL,
    market STRING(8) NOT NULL,
    source_version INT64 NOT NULL,
    shard_id INT64 NOT NULL, -- 0 for ordinary accounts; 0..15 for a flagged mega-merchant
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP, -- NULL until the customer-facing status is terminal
) PRIMARY KEY (payment_id, leg),
  ROW DELETION POLICY (OLDER_THAN(expires_at, INTERVAL 0 DAY));

-- Unique constraints the services already treat as fences.
CREATE UNIQUE INDEX idx_transfers_idempotency
    ON transfers (caller_id, idempotency_key);

-- One intent becomes at most one transfer. Without this, a confirm that inserts the
-- transfer and then fails to mark the intent CONFIRMED can be retried into a second payout.
CREATE UNIQUE INDEX idx_transfers_payment_intent
    ON transfers (payment_intent_id);

-- Our provider reference is minted once and handed to every attempt. Callbacks look
-- the transfer up by this value, so two transfers must not share it.
CREATE UNIQUE INDEX idx_transfers_provider_reference
    ON transfers (provider_reference);

CREATE UNIQUE INDEX idx_incoming_credits_ingress
    ON incoming_credits (provider, provider_ref);

-- A redelivered book transfer finds the first credit instead of adding another.
CREATE UNIQUE INDEX idx_internal_credits_source
    ON internal_credits (source_transfer_id);

-- Work that status checks, recovery, and acceptance timeouts look for. NULL_FILTERED keeps
-- finished payments out, so the index stays small. The id follows the state because a
-- timestamp there would send every write to one split. STORING answers those queries from the index.
CREATE NULL_FILTERED INDEX idx_transfers_open
    ON transfers (open_state, transfer_id)
    STORING (next_status_check_at, updated_at);

CREATE NULL_FILTERED INDEX idx_incoming_credits_open
    ON incoming_credits (open_state, credit_id)
    STORING (acceptance_deadline, updated_at);

-- Recent changes, for drift repair. Sixteen shards spread the ever-growing timestamp.
CREATE INDEX idx_transfers_updated
    ON transfers (update_shard, updated_at);

CREATE INDEX idx_incoming_credits_updated
    ON incoming_credits (update_shard, updated_at);

CREATE INDEX idx_internal_credits_updated
    ON internal_credits (update_shard, credited_at);

-- Covering feed index. STORING lets a customer page be read from the index alone. The
-- trade-off is write amplification: every projection upsert rewrites the base row and this
-- index. That is acceptable for a read model whose query path is the product. An ordinary
-- account uses shard 0. A flagged high-volume account writes shards 0..15, so its feed is
-- not a single hotspot; the reader takes one page per shard and merges them in Java.
CREATE INDEX idx_customer_payments_feed
    ON customer_payments (customer_account_id, shard_id, created_at DESC, payment_id DESC, source DESC, leg DESC)
    STORING (status, amount_minor, currency, market, source_version, updated_at);

-- Find an attempt from the scheme's reference, for reconciliation. A callback finds its
-- transfer through idx_transfers_provider_reference.
CREATE INDEX idx_transfer_attempts_provider_ref
    ON transfer_attempts (provider_code, provider_ref)
    STORING (state, sequence, updated_at);

-- The feed for everything outside this service. Each event carries its aggregate version, so
-- a consumer can order events and notice a gap. A translator turns some of them into public
-- integration events; the rows themselves are private. Seven days of retention covers a
-- weekend outage of the reader. Replay older events from the table.
CREATE CHANGE STREAM domain_events_stream
FOR domain_events
OPTIONS (
    retention_period = '7d',
    value_capture_type = 'NEW_ROW'
);

-- Rows as they look after each commit, for the archive mover and analytics.
CREATE CHANGE STREAM payments_change_stream
FOR transfers, transfer_attempts, incoming_credits, credit_returns, customer_payments
OPTIONS (
    retention_period = '7d',
    value_capture_type = 'NEW_ROW'
);
