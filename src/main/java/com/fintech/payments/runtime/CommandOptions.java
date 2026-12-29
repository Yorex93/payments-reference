package com.fintech.payments.runtime;

import java.time.Duration;

/**
 * How hard to try when a command loses a conflict. No new attempt starts once
 * {@code retryFor} has passed; an attempt already running is not interrupted.
 */
public record CommandOptions(int maxAttempts, Duration retryFor) {
    public static final CommandOptions DEFAULT = new CommandOptions(3, Duration.ofSeconds(2));

    public CommandOptions {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("a command needs at least one attempt");
        }
        if (retryFor == null || retryFor.isNegative()) {
            throw new IllegalArgumentException("retryFor must not be negative");
        }
    }

    public static CommandOptions noRetry() {
        return new CommandOptions(1, Duration.ZERO);
    }
}
