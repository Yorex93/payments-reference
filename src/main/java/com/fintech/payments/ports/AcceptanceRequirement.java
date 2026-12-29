package com.fintech.payments.ports;

/**
 * Whether inbound funds may become spendable immediately. {@link #NONE} posts
 * {@code credit:{id}}. {@link #MERCHANT_ACCEPTANCE} posts {@code escrow:{id}} and waits.
 */
public enum AcceptanceRequirement {
    NONE,
    MERCHANT_ACCEPTANCE
}
