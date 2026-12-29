package com.fintech.payments.projection;

/**
 * Which side of a customer account a projected row describes. An ordinary payout or
 * credit is one leg. An internal book transfer writes both, sharing {@code payment_id}.
 */
public enum CustomerPaymentLeg {
    DEBIT,
    CREDIT
}
