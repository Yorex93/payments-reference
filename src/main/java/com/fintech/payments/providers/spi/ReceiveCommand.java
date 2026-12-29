package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;

/**
 * Inbound message after normalisation. The inbound service trusts the market and the
 * address type because the adapter already checked them, and it dedupes on
 * {@code provider} plus {@code providerRef} before creating a credit.
 */
public record ReceiveCommand(
        Market market,
        String method,
        String provider,
        String providerRef,
        Money amount,
        Destination payer,
        String destinationAccountRef,
        ConfigStamp stamp,
        Instant receivedAt
) {
    /** Refused here, before anything is stored, so that the provider hears of it. */
    public ReceiveCommand {
        Limits.require(method, "method", Limits.CODE);
        Limits.require(provider, "provider", Limits.CODE);
        Limits.require(providerRef, "provider reference", Limits.IDENTIFIER);
        Limits.require(destinationAccountRef, "destination account", Limits.IDENTIFIER);
    }
}
