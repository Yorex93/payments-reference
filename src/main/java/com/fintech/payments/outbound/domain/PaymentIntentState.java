package com.fintech.payments.outbound.domain;

/**
 * Quote lifecycle. Only {@link #PREPARED} can become a transfer. Expiry
 * exists so a confirm racing the clock cannot reserve funds on an abandoned quote.
 */
public enum PaymentIntentState {
    PREPARED,
    CONFIRMED,
    EXPIRED
}
