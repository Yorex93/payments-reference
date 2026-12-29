/**
 * Anti-corruption ports for systems that sit outside the payments model.
 *
 * <p>Core banking, virtual accounts, POS terminals, screening, the outbox, the unified
 * read model, and the customer-payment snapshot are ports because their real
 * implementations are not this bounded context and must not dictate aggregate shape.
 * Money leaves or enters the ledger only through the idempotency keys in {@code LedgerKeys}
 * ({@code hold:}, {@code post:}, {@code release:}, {@code credit:}, {@code escrow:},
 * {@code settle:}, {@code return:}). A retried drain of the same key is a no-op at the
 * ledger, which is what makes the outbox safe to deliver more than once. The customer
 * snapshot carries the internal state name; the projector, not the aggregate, maps it.
 */
package com.fintech.payments.ports;
