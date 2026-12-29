package com.fintech.payments.inbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/**
 * Merchant reject command. The return is started only if this caller wins the version.
 * {@code actor} is who decided, or null when the request does not say.
 */
public record RejectIncomingCreditCommand(UUID creditId, long expectedVersion, String reason, String actor) {
    public RejectIncomingCreditCommand {
        if (creditId == null) {
            throw new IllegalArgumentException("creditId is required");
        }
        Limits.require(reason, "reason", Limits.REASON);
        if (actor != null) {
            Limits.require(actor, "actor", Limits.IDENTIFIER);
        }
    }

    public RejectIncomingCreditCommand(UUID creditId, long expectedVersion, String reason) {
        this(creditId, expectedVersion, reason, null);
    }
}
