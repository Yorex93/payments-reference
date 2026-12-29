package com.fintech.payments.ports;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * Payload of an internal book transfer. {@code sourceTransferId} is the outbound
 * aggregate; inbound stores its own id for the read model and does not reuse this one,
 * because the two rows are different facts.
 */
public record InternalCreditNotice(
        UUID sourceTransferId,
        String destinationAccountRef,
        Money amount,
        Market market,
        Instant creditedAt
) {
}
