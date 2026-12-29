/**
 * Customer-visible payment projection.
 *
 * <p>This is a read model, not a third payments aggregate. Outbound {@code Transfer},
 * inbound {@code IncomingCredit}, and {@code CreditReturn} each project one
 * customer-visible leg. An internal book transfer projects two legs, {@code DEBIT} and
 * {@code CREDIT}, keyed by {@code (payment_id, leg)}. Query paths read this store, never
 * the aggregates, so a feed page cannot drive a state transition.
 *
 * <p>Upserts are version-guarded: a row is replaced only when
 * {@code incoming_version > existing.source_version}. Customer status is an explicit map
 * from the internal state; {@code SUBMITTED} and {@code UNKNOWN} both become
 * {@code PROCESSING}, and {@code UNKNOWN} is never stored. Pagination is keyset-only.
 * Drift repair reuses the same projector.
 *
 * <p>This package may depend on {@code ports} and {@code shared}. It must not depend on
 * {@code outbound}, {@code inbound}, adapters, or roles.
 */
package com.fintech.payments.projection;
