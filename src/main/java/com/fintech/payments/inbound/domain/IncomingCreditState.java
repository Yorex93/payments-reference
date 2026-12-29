package com.fintech.payments.inbound.domain;

/**
 * States of an {@link IncomingCredit}.
 *
 * <p>{@link #AWAITING_ACCEPTANCE} means the funds are in core-banking escrow, not in the
 * merchant's spendable balance. {@link #CREDITED} is the first moment they are spendable.
 * {@link #RETURN_PENDING} keeps the credit out of both a second credit and a second return
 * while the market's {@code ReturnStrategy} runs. {@link #IN_REVIEW} and {@link #BLOCKED} are
 * screening holds: the money is in escrow, and only staff can credit it or give it back.
 * {@link #RECEIVED} lasts only while nobody has the account; that money is in escrow too.
 */
public enum IncomingCreditState {
    RECEIVED,
    SCREENING,
    IN_REVIEW,
    BLOCKED,
    AWAITING_ACCEPTANCE,
    CREDITED,
    RETURN_PENDING,
    RETURNED
}
