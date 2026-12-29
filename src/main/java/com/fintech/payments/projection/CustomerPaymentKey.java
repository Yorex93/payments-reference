package com.fintech.payments.projection;

import java.util.UUID;

/**
 * Primary key of {@code customer_payments}. Internal book transfers share
 * {@code paymentId} and differ on {@code leg}.
 */
public record CustomerPaymentKey(UUID paymentId, CustomerPaymentLeg leg) {
    public CustomerPaymentKey {
        if (paymentId == null || leg == null) {
            throw new IllegalArgumentException("customer payment key is incomplete");
        }
    }
}
