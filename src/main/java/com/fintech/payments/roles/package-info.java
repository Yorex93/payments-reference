/**
 * Process roles over one composition root.
 *
 * <p>{@code payments-api} takes prepare, confirm, and merchant decisions. {@code payments-callbacks}
 * turns a provider message into a command. {@code payments-workers} drains the outbox onto the
 * ledger, the support read model, and {@code customer_payments}. {@code payments-scheduler}
 * runs status queries, acceptance timeouts, and customer-payment drift repair. Splitting them
 * here, even inside one JVM, keeps a callback from growing a second copy of the money rules
 * and keeps the scheduler from deciding policy of its own. API commands bind a
 * {@code ScopedValue} correlation id so virtual-thread prepare and detached provider calls
 * keep the same trace without a {@code ThreadLocal}.
 *
 * <p>The domain packages do not depend on this package. Roles depend inward.
 */
package com.fintech.payments.roles;
