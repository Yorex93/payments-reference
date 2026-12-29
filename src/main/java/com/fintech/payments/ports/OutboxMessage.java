package com.fintech.payments.ports;

import com.fintech.payments.shared.CommandContext;

import java.time.Instant;
import java.util.UUID;

/**
 * One outbox row. Messages with the same {@code stream} are delivered in order; different
 * streams are independent. {@code command} is what caused it. {@code attempts} counts
 * failed deliveries.
 */
public record OutboxMessage(
        UUID id,
        int partition,
        String stream,
        OutboxIntent intent,
        CommandContext command,
        Instant createdAt,
        int attempts,
        boolean published
) {
}
