package com.fintech.payments.inbound.domain;

/**
 * Progress of a {@link CreditReturn}. {@link #UNKNOWN} is not a failure: the return may
 * have left, so the credit stays in {@code RETURN_PENDING} and escrow is not settled.
 */
public enum CreditReturnState {
    /** Decided. Its money is being set aside and nothing has been sent, so it can always be continued. */
    FUNDING,
    /** About to be sent, or sent without an answer. */
    REQUESTED,
    SUBMITTED,
    COMPLETED,
    FAILED,
    UNKNOWN,
    /** Given up before any money was taken back for it. The customer keeps the credit. */
    CANCELLED
}
