package com.fintech.payments.inbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/**
 * Merchant accept command. {@code expectedVersion} is the optimistic-lock token the
 * merchant read; a stale value becomes {@link DecisionResult.Unchanged}.
 */
public record AcceptIncomingCreditCommand(UUID creditId, long expectedVersion, String actor) {
    public AcceptIncomingCreditCommand {
        if (creditId == null) {
            throw new IllegalArgumentException("creditId is required");
        }
        Limits.require(actor, "actor", Limits.IDENTIFIER);
    }
}
