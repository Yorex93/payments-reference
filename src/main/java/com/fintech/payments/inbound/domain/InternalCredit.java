package com.fintech.payments.inbound.domain;

import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Versioned;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Record of a book transfer that never left the institution. It is not an
 * {@link IncomingCredit}: there is no scheme notification and no
 * {@code (provider, providerRef)} to dedupe. {@code sourceTransferId} is unique instead.
 * It never changes, so its version stays 0.
 */
public record InternalCredit(
        UUID id,
        UUID sourceTransferId,
        Money amount,
        Market market,
        String destinationAccountRef,
        Instant creditedAt
) implements Versioned {
    public static Change<InternalCredit> record(
            UUID sourceTransferId, Money amount, Market market, String destinationAccountRef, Instant creditedAt
    ) {
        var credit = new InternalCredit(UUID.randomUUID(), sourceTransferId, amount, market, destinationAccountRef, creditedAt);
        return new Change<>(credit, List.of(new IncomingCreditEvent.InternalCreditRecorded(
                UUID.randomUUID(), credit.id(), 0, creditedAt, sourceTransferId, amount)));
    }

    @Override
    public long version() {
        return 0;
    }
}
