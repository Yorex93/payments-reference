package com.fintech.payments.projection;

/**
 * Status a customer is allowed to see.
 *
 * <p>{@link #PROCESSING} covers every in-flight internal state, including
 * {@code SUBMITTED} and {@code UNKNOWN}. The internal name {@code UNKNOWN} is an
 * operations fact: the provider may already have the money. Showing it to a customer
 * would invite a retry that the send-once fence exists to prevent.
 */
public enum CustomerPaymentStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED,
    RETURNED;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == RETURNED;
    }
}
