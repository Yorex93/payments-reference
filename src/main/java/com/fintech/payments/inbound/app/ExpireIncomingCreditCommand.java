package com.fintech.payments.inbound.app;

import java.time.Instant;
import java.util.UUID;

/**
 * Acceptance-timeout command. {@code now} is supplied so a test clock can fire the
 * same path the scheduler uses.
 */
public record ExpireIncomingCreditCommand(UUID creditId, long expectedVersion, Instant now) {
    public ExpireIncomingCreditCommand {
        if (creditId == null || now == null) {
            throw new IllegalArgumentException("creditId and now are required");
        }
    }
}
