package com.fintech.payments.shared;

import java.util.UUID;

/**
 * Who started a flow, and what every command in it shares. Each command receives it, so it
 * can check who is asking. {@code causationId} is the command that started the flow, or null when
 * it came from outside.
 */
public record Caller(Principal principal, String correlationId, UUID causationId) {
    public Caller {
        if (principal == null) {
            throw new IllegalArgumentException("principal is required");
        }
        Limits.require(correlationId, "correlation id", Limits.IDENTIFIER);
    }
}
