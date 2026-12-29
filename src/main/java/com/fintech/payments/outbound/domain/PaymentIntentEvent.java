package com.fintech.payments.outbound.domain;

import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/** What happened to a {@link PaymentIntent}. */
public sealed interface PaymentIntentEvent extends DomainEvent {
    record IntentPrepared(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, Market market, Money amount)
            implements PaymentIntentEvent {
        @Override
        public String type() {
            return "payment_intent.prepared";
        }
    }

    record IntentConfirmed(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID transferId)
            implements PaymentIntentEvent {
        @Override
        public String type() {
            return "payment_intent.confirmed";
        }
    }

    record IntentExpired(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements PaymentIntentEvent {
        @Override
        public String type() {
            return "payment_intent.expired";
        }
    }
}
