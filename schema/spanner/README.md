# Spanner GoogleSQL schema

`migrations` holds the schema the `adapter/spanner` stores use. The integration tests build
their databases with it on the Spanner emulator, so a mistake in it fails the build. The `migrate` role holds a lock while it runs, so two at once are safe,
and it refuses a database whose tables lack columns that the migrations created.

## Changing the schema

Add a file with the next number, such as `V0042__what_it_does.sql`, one column per line. Never edit one that has been applied: its checksum is
stored, and the service refuses to start on a mismatch. Two rules, both tested:

- **Only add.** The previous release runs while a migration is applied, and must be able to
  come back. Drop what is unused one release later.
- **Use `IF NOT EXISTS`.** Spanner has no transaction around schema changes, so an interrupted
  migration runs again from its start.

## Keys

Primary keys are UUIDv4 strings. A monotonic key (a counter, a ULID, a timestamp prefix)
lands every insert on the latest split. UUIDv4 spreads those inserts. The Java aggregates
already mint `UUID.randomUUID()` for the same reason.

## Interleaving

`transfer_attempts` is `INTERLEAVE IN PARENT transfers ON DELETE CASCADE`. Attempts are
entities of the transfer, not their own aggregate: the send-once fence is a property of
the parent. Interleaving keeps the parent and its attempts on one split. Cascade matters
once `expires_at` is set and the row deletion policy removes a terminal transfer.

`credit_returns` is interleaved in `incoming_credits` for the same reason.

## JSON and typed columns

`destination_details`, `payer_details`, `policy_version_body`, and `outcome_body` are `JSON` because their shape differs by market or by provider.
`state`, `version`, `amount_minor`, `provider_reference`, `created_at`, and the customer
feed columns stay typed. A query that drives money or pagination must not depend on
parsing JSON.

## Covering indexes

`idx_customer_payments_feed` uses `STORING (...)` so a feed page is read from the index alone.
Each stored column is rewritten on every update of the base row. That write amplification is
accepted on the read model, not on the transfer itself. `shard_id` is 0 for an ordinary
account and 0..15 for one flagged as a mega-merchant; the reader takes one page per shard and
merges them in Java.

`idx_transfers_open` and `idx_incoming_credits_open` hold only unfinished payments, for status
checks and recovery. `idx_transfer_attempts_disputed` holds only attempts that staff have to
settle. The `_updated` indexes lead with a shard because a bare timestamp would
send every write to one split.

## Events and outbox

`domain_events` has one row per aggregate version, written in the transaction that changed the
state. It is the only record of state history and of routing decisions, so it is never deleted.

`outbox` holds work owed to the ledger, the read models, and the terminals. Its key is
`(partition_id, committed_at, message_id)`: 64 partitions spread the writes, and a relay reads
its partition in commit order. Rows are deleted once delivered. `outbox_partitions` says which
instance is working on which partition.

`outbox_set_aside` keeps messages that could never be delivered and that staff gave up on, with who and why.

`command_log` answers "did my commit happen?" when Spanner's reply is lost. It is kept 90 days.

## Provider messages and switches

`provider_messages` keeps every callback word for word for 90 days, stored before anything reads
it. The `raw_callback` columns were meant for this and are empty; a later release can drop them.

`provider_switches` has one row per change, so it also says who stopped a provider and why.

## Ledger differences and jobs

`ledger_differences` keeps each payment that did not agree with the ledger, until it does or staff
explain it. `scheduled_jobs` says how far a periodic job has come and which scheduler runs it, so an
outage leaves no gap and two schedulers do not repeat each other.

`credit_returns.payouts` lists every transfer that tried to pay a return. It is NULL on rows from
before that column, and then `return_transfer_id` is the only one known.

## Row deletion

`expires_at` (or `row_expires_at` on intents) decides when the `ROW DELETION POLICY` removes a
row. NULL never matches, so an open payment cannot expire. Quotes set it, to 90 days after they
expire. **Nothing sets it on payments yet**: the archive mover that should does not exist, and
deleting a payment before it is archived would lose it.

## Change streams

`domain_events_stream` feeds everything outside this service. Consumers order events by
`aggregate_version` and publish public integration events from them. `payments_change_stream`
carries whole rows for archiving and analytics. Both keep seven days.
