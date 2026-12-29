package com.fintech.payments.outbound.domain;

import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Versioned;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A priced, routable quote. It is deliberately not a {@link Transfer}: prepare must be
 * repeatable and free of ledger side effects, so the caller can show a review step and
 * walk away. Confirm is what mints the transfer and the idempotency record.
 *
 * <p>{@code routeAvailable} is a hint captured at prepare time. Confirm checks again,
 * because a kill switch or a health change may have removed the route while the intent
 * sat in {@link PaymentIntentState#PREPARED}. {@code expiresAt} stops a stale quote from
 * becoming a transfer under a config stamp the caller no longer sees.
 */
public record PaymentIntent(
        UUID id,
        long version,
        PaymentIntentState state,
        Market market,
        String callerId,
        Money amount,
        Destination destination,
        String channel,
        ConfigStamp stamp,
        boolean routeAvailable,
        UUID transferId,
        Instant createdAt,
        Instant expiresAt
) implements Versioned {
    public PaymentIntent {
        if (id == null || state == null || market == null || amount == null || destination == null || stamp == null) {
            throw new IllegalArgumentException("payment intent is incomplete");
        }
        Limits.require(callerId, "caller", Limits.IDENTIFIER);
        Limits.require(channel, "channel", Limits.CHANNEL);
        if (createdAt == null || expiresAt == null) {
            throw new IllegalArgumentException("intent timestamps are required");
        }
    }

    /**
     * Rebuilds an intent from a persistence row.
     */
    public static PaymentIntent reconstitute(
            UUID id,
            long version,
            PaymentIntentState state,
            Market market,
            String callerId,
            Money amount,
            Destination destination,
            String channel,
            ConfigStamp stamp,
            boolean routeAvailable,
            UUID transferId,
            Instant createdAt,
            Instant expiresAt
    ) {
        return new PaymentIntent(
                id,
                version,
                state,
                market,
                callerId,
                amount,
                destination,
                channel,
                stamp,
                routeAvailable,
                transferId,
                createdAt,
                expiresAt
        );
    }

    public static Change<PaymentIntent> prepare(
            Market market,
            String callerId,
            Money amount,
            Destination destination,
            String channel,
            ConfigStamp stamp,
            boolean routeAvailable,
            Instant now,
            Instant expiresAt
    ) {
        var next = new PaymentIntent(
                UUID.randomUUID(),
                0,
                PaymentIntentState.PREPARED,
                market,
                callerId,
                amount,
                destination,
                channel,
                stamp,
                routeAvailable,
                null,
                now,
                expiresAt
        );
        return changed(next, new PaymentIntentEvent.IntentPrepared(
                UUID.randomUUID(), next.id(), next.version(), now, market, amount));
    }

    public boolean overdue(Instant now) {
        return state == PaymentIntentState.PREPARED && now.isAfter(expiresAt);
    }

    public Change<PaymentIntent> confirm(UUID confirmedTransferId, Instant now) {
        requirePrepared();
        var next = copy(PaymentIntentState.CONFIRMED, confirmedTransferId);
        return changed(next, new PaymentIntentEvent.IntentConfirmed(
                UUID.randomUUID(), next.id(), next.version(), now, confirmedTransferId));
    }

    public Change<PaymentIntent> expire(Instant now) {
        requirePrepared();
        var next = copy(PaymentIntentState.EXPIRED, transferId);
        return changed(next, new PaymentIntentEvent.IntentExpired(UUID.randomUUID(), next.id(), next.version(), now));
    }

    private void requirePrepared() {
        if (state != PaymentIntentState.PREPARED) {
            throw new IllegalStateException("payment intent is " + state);
        }
    }

    private static Change<PaymentIntent> changed(PaymentIntent next, PaymentIntentEvent event) {
        return new Change<>(next, List.of(event));
    }

    private PaymentIntent copy(PaymentIntentState next, UUID nextTransferId) {
        return new PaymentIntent(
                id,
                version + 1,
                next,
                market,
                callerId,
                amount,
                destination,
                channel,
                stamp,
                routeAvailable,
                nextTransferId,
                createdAt,
                expiresAt
        );
    }
}
