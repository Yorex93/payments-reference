package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.util.UUID;

/**
 * What every return strategy is given. No scheme fields: a strategy that needs a
 * message type or a new transfer builds those itself. {@code payerDestination} is where
 * the money goes back, which for Nigeria becomes the destination of a {@code RETURN} transfer.
 * {@code attempt} starts at 1. A later one means that every earlier one definitely moved nothing.
 */
public record ReturnInstruction(
        UUID creditId,
        Market market,
        Money amount,
        Destination payerDestination,
        ConfigStamp stamp,
        String sourceAccountRef,
        String reason,
        int attempt
) {
}
