package com.fintech.payments.inbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/**
 * Return request against a credited inbound payment.
 * {@code actor} is who decided, or null when the request does not say.
 */
public record RequestIncomingCreditReturnCommand(UUID creditId, long expectedVersion, String reason, String actor) {
    public RequestIncomingCreditReturnCommand {
        if (creditId == null) {
            throw new IllegalArgumentException("creditId is required");
        }
        Limits.require(reason, "reason", Limits.REASON);
    }

    public RequestIncomingCreditReturnCommand(UUID creditId, long expectedVersion, String reason) {
        this(creditId, expectedVersion, reason, null);
    }
}
