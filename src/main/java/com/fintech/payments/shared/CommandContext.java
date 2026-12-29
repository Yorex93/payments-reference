package com.fintech.payments.shared;

import java.util.UUID;

/**
 * Who asked for a change and why. Stored beside every domain event.
 *
 * <p>{@code correlationId} is shared by the whole flow. {@code causationId} is the
 * command that triggered this one, or null when it came from outside.
 */
public record CommandContext(UUID commandId, String name, Principal principal, String correlationId, UUID causationId) {
    public CommandContext {
        if (commandId == null) {
            throw new IllegalArgumentException("command id is required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("command name is required");
        }
        if (principal == null) {
            throw new IllegalArgumentException("command principal is required");
        }
        Limits.require(correlationId, "correlation id", Limits.IDENTIFIER);
    }
}
