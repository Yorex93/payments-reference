package com.fintech.payments.ports;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * Source-side facts the customer-payment projector needs. Outbound and inbound publish
 * this through the outbox so neither context depends on the read-model package.
 *
 * <p>{@code internalState} is the aggregate's own state name, including {@code UNKNOWN}.
 * The projector maps that name onto a customer-facing status and must never store
 * {@code UNKNOWN} on {@code customer_payments}. {@code sourceVersion} is the aggregate
 * version the upsert compares.
 */
public record CustomerPaymentSnapshot(
        UUID paymentId,
        String leg,
        String customerAccountId,
        String source,
        String internalState,
        Money amount,
        Market market,
        long sourceVersion,
        Instant createdAt,
        Instant updatedAt
) {
    public CustomerPaymentSnapshot {
        if (paymentId == null || amount == null || market == null || createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("customer payment snapshot is incomplete");
        }
        if (leg == null || leg.isBlank() || customerAccountId == null || customerAccountId.isBlank()) {
            throw new IllegalArgumentException("customer payment leg and account are required");
        }
        if (source == null || source.isBlank() || internalState == null || internalState.isBlank()) {
            throw new IllegalArgumentException("customer payment source and state are required");
        }
    }
}
