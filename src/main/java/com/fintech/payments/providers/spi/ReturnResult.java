package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.ProviderOutcome;

import java.util.UUID;

/**
 * What a strategy did. {@code mechanism} distinguishes an outbound transfer from a scheme
 * message. {@code returnTransferId} is set only for the transfer mechanism.
 * {@code schemeMessageType} is set only for a scheme return. {@code outcome} is the same
 * four-way result used on the way out, so an unknown return does not release escrow.
 */
public record ReturnResult(
        String mechanism,
        UUID returnTransferId,
        String schemeMessageType,
        ProviderOutcome outcome
) {
}
