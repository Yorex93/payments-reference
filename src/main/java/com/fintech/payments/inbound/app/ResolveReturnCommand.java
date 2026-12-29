package com.fintech.payments.inbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/**
 * What staff found out about a return whose outcome the service cannot know.
 *
 * @param paid     whether the payer has the money. {@code false} allows it to be sent again
 * @param evidence where they looked it up, such as the scheme's reference
 */
public record ResolveReturnCommand(UUID creditId, long expectedVersion, String actor, boolean paid, String evidence) {
    public ResolveReturnCommand {
        if (creditId == null) {
            throw new IllegalArgumentException("creditId is required");
        }
        Limits.require(actor, "actor", Limits.IDENTIFIER);
        Limits.require(evidence, "evidence", Limits.IDENTIFIER);
    }
}
