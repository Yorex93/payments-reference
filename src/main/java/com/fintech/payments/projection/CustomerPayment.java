package com.fintech.payments.projection;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * One customer-visible leg of a payment. The identity is {@code (paymentId, leg)}.
 * {@code sourceVersion} is the aggregate version that produced this row; a later upsert
 * wins only when its version is strictly greater.
 */
public record CustomerPayment(
        UUID paymentId,
        CustomerPaymentLeg leg,
        String customerAccountId,
        CustomerPaymentSource source,
        CustomerPaymentStatus status,
        Money amount,
        Market market,
        long sourceVersion,
        int shardId,
        Instant createdAt,
        Instant updatedAt
) {
    public CustomerPayment {
        if (paymentId == null || leg == null || source == null || status == null || amount == null || market == null) {
            throw new IllegalArgumentException("customer payment is incomplete");
        }
        if (customerAccountId == null || customerAccountId.isBlank()) {
            throw new IllegalArgumentException("customer account is required");
        }
        if (createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("customer payment timestamps are required");
        }
        if (shardId < 0 || shardId > MegaMerchantShards.MAX_SHARD) {
            throw new IllegalArgumentException("shard_id must be 0.." + MegaMerchantShards.MAX_SHARD);
        }
        if (status.name().equals("UNKNOWN")) {
            throw new IllegalArgumentException("UNKNOWN must not leak onto a customer payment");
        }
    }

    public CustomerPaymentKey key() {
        return new CustomerPaymentKey(paymentId, leg);
    }
}
