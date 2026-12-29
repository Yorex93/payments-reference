/**
 * Inbound bounded context: money has arrived and we must decide whether it becomes spendable.
 *
 * <p>{@code IncomingCredit} is its own aggregate, distinct from outbound {@code Transfer}, because the
 * lifecycles and the ledger keys differ. An outbound payment is a hold that is later captured
 * or released. An inbound credit is either posted to a spendable balance or parked in
 * core-banking escrow until a merchant accepts it. Deduplication is the scheme's own
 * {@code (provider, providerRef)}, applied at ingress, not the caller's idempotency key.
 *
 * <p>Returns do not branch on market inside the aggregate. The context asks a
 * {@code ReturnStrategy} and records the outcome. Nigeria's strategy happens to open an
 * outbound transfer; Egypt and South Africa send a scheme return. That choice stays in the
 * adapter, which is why this package must not depend on {@code outbound}.
 */
package com.fintech.payments.inbound;
