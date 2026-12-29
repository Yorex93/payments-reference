package com.fintech.payments.outbound.app;

import com.fintech.payments.shared.Limits;

/** @param stop whether to stop the provider or to start it again */
public record ProviderSwitchCommand(String providerCode, boolean stop, String actor, String reason) {
    public ProviderSwitchCommand {
        Limits.require(providerCode, "provider code", Limits.CODE);
        Limits.require(actor, "actor", Limits.IDENTIFIER);
        Limits.require(reason, "reason", Limits.REASON);
    }
}
