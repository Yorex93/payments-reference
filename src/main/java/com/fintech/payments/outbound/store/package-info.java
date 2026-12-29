/**
 * Persistence boundary for outbound aggregates.
 *
 * <p>The repository, not the caller, owns the optimistic lock: {@code update} applies a
 * mutation only when the stored version is the one the caller read, and the mutation
 * must advance that version by exactly one. Idempotency is unique on
 * {@code (callerId, idempotencyKey)} so a replay cannot insert a second transfer.
 * The in-memory class is the demo adapter; a Spanner adapter would use the same keys.
 */
package com.fintech.payments.outbound.store;
