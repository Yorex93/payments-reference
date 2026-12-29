package com.fintech.payments.outbound.app;

import com.fintech.payments.shared.ProviderOutcome;

/**
 * Normalised outbound provider callback. Matching uses our provider reference, not a
 * caller-supplied transfer id, because the scheme echoes the reference we minted.
 */
public record ProviderCallbackCommand(
        String providerCode,
        String providerReference,
        ProviderOutcome outcome
) {
    public ProviderCallbackCommand {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("providerCode is required");
        }
        if (providerReference == null || providerReference.isBlank()) {
            throw new IllegalArgumentException("providerReference is required");
        }
        if (outcome == null) {
            throw new IllegalArgumentException("outcome is required");
        }
    }
}
