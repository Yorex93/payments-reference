package com.fintech.payments.ports;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the unified read model. Outbound, inbound, and internal credits all project
 * here so a support view does not join the two aggregates. {@code version} is the
 * aggregate version, and the projection keeps the higher one when a redelivery arrives late.
 */
public record PaymentActivity(
        UUID id,
        String direction,
        Market market,
        String state,
        Money amount,
        long version,
        Instant updatedAt
) {
}
