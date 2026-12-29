package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.util.UUID;

/**
 * One submit. {@code providerReference} is our stable reference for the transfer.
 * {@code attemptId} identifies this send, so a failover is a new submit with the same
 * provider reference and a new attempt. Adapters must not invent a second debit for the
 * same attempt.
 */
public record ProviderSubmit(
        String providerReference,
        UUID transferId,
        UUID attemptId,
        Money amount,
        Destination destination,
        Market market
) {
}
