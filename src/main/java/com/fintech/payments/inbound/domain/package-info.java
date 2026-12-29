/**
 * Inbound domain model. No scheme clients and no ledger calls.
 *
 * <p>{@code IncomingCredit} is the aggregate. {@code CreditReturn} belongs to it, because
 * a return is a decision about that credit, not a second payment aggregate. {@code InternalCredit}
 * records a book transfer that never left the institution. Merchant acceptance is a state
 * of the credit, not a flag on a spendable balance.
 */
package com.fintech.payments.inbound.domain;
