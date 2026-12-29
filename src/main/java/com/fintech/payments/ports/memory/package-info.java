/**
 * In-memory doubles for the ports, used by the demo and the tests.
 *
 * <p>They are not a persistence design. They do copy the safety properties a real ledger and
 * a real outbox must keep: idempotent posting by key, a hold that cannot be both captured
 * and released, and escrow that cannot be both settled and returned. {@code DelegatingInternalCreditPort}
 * exists only to break the composition cycle between an internal outbound transfer and the
 * inbound service that records it.
 */
package com.fintech.payments.ports.memory;
