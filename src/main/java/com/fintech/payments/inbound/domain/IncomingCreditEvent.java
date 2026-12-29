package com.fintech.payments.inbound.domain;

import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/** What happened to an {@link IncomingCredit} or an {@link InternalCredit}. Account details stay out. */
public sealed interface IncomingCreditEvent extends DomainEvent {
    record CreditReceived(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            Market market, String method, String provider, String providerRef, Money amount
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.received";
        }
    }

    /** Nobody has the account this money is for. It waits in escrow. */
    record Unmatched(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.unmatched";
        }
    }

    record ScreeningStarted(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.screening_started";
        }
    }

    record SentToReview(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.sent_to_review";
        }
    }

    record Blocked(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.blocked";
        }
    }

    /** Staff overruled screening. The command that carries this event names them. */
    record HoldCleared(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, String reason)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.hold_cleared";
        }
    }

    record AcceptanceAwaited(UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, Instant deadline)
            implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.awaiting_acceptance";
        }
    }

    /** {@code acceptedBy} is the merchant, or the member of staff who overruled screening, or null when nobody had to decide. */
    record Credited(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, Money amount, String acceptedBy
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.credited";
        }
    }

    record ReturnRequested(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID returnId, String reason
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.return_requested";
        }
    }

    /** The return was sent, failed, or has no known outcome. The credit stays {@code RETURN_PENDING}. */
    record ReturnProgressed(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID returnId, CreditReturnState state
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.return_" + state.name().toLowerCase(Locale.ROOT);
        }
    }

    /** A failed return is about to be sent again. */
    record ReturnRetried(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID returnId, int attempt
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.return_retried";
        }
    }

    record Returned(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID returnId, String mechanism, UUID returnTransferId
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "incoming_credit.returned";
        }
    }

    record InternalCreditRecorded(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID sourceTransferId, Money amount
    ) implements IncomingCreditEvent {
        @Override
        public String type() {
            return "internal_credit.recorded";
        }
    }
}
