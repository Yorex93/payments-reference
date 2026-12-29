package com.fintech.payments.inbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/** A decision that has to name who took it. {@code expectedVersion} is what they were looking at. */
public record StaffDecisionCommand(UUID creditId, long expectedVersion, String actor, String reason) {
    public StaffDecisionCommand {
        if (creditId == null) {
            throw new IllegalArgumentException("creditId is required");
        }
        Limits.require(actor, "actor", Limits.IDENTIFIER);
        Limits.require(reason, "reason", Limits.REASON);
    }
}
