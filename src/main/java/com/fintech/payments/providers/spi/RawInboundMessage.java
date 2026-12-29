package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;

/**
 * Scheme notification before a market adapter has accepted it. Callbacks pass this to
 * the adapter that owns {@code provider}; the adapter rejects the wrong market, method,
 * or address type. {@code providerRef} is the scheme's id and becomes the ingress dedupe key.
 */
public record RawInboundMessage(
        String provider,
        Market market,
        String method,
        String providerRef,
        Money amount,
        Destination payer,
        String destinationAccountRef,
        ConfigStamp stamp,
        Instant receivedAt
) {
}
