package com.fintech.payments.inbound.app;

import java.time.Instant;
import java.util.UUID;

/**
 * A credit that will not finish without a person.
 *
 * @param since   when it last changed
 * @param overdue whether it should have been dealt with by now. This is what alerts count
 */
public record CreditAttention(UUID creditId, long version, Reason reason, Instant since, boolean overdue) {
    public enum Reason {
        /** The money is for an account nobody has. It is in escrow, and staff can give it back. */
        NO_ACCOUNT,
        IN_REVIEW,
        BLOCKED,
        /** Nobody was paid, and no attempt is left. The money is in the return account unless the customer had spent it. */
        RETURN_FAILED,
        /** The payer may or may not have been paid. Sending it again could pay twice. */
        RETURN_UNCLEAR,
        /** Something this service needs is away, or the merchant's deadline passed and nothing happened. Recovery goes on by itself. */
        STUCK
    }
}
