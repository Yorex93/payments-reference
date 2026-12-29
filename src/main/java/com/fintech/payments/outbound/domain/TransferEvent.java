package com.fintech.payments.outbound.domain;

import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;

import java.time.Instant;
import java.util.UUID;

/**
 * What happened to a {@link Transfer}. Internal to this service: other teams should get their
 * own versioned integration event, not these records. Account numbers and
 * destinations are left out on purpose, because events are copied more widely than rows.
 */
public sealed interface TransferEvent extends DomainEvent {

    record TransferReceived(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID paymentIntentId, Market market, TransferProfile profile, Money amount
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.received";
        }
    }

    record TransferValidated(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.validated";
        }
    }

    record TransferRejected(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, String reason
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.rejected";
        }
    }

    /**
     * The transfer moved to {@code FUNDS_RESERVED}. The ledger hold is its own command
     * and may still be on its way.
     */
    record FundsReserved(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, Money amount
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.funds_reserved";
        }
    }

    /** {@code routing} is the only record of why this provider was chosen; the transfer does not keep it. */
    record AttemptStarted(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, int sequence, RoutingDecision routing
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.attempt_started";
        }
    }

    record AttemptAccepted(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, String providerCode, String providerRef
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.attempt_accepted";
        }
    }

    /** One provider declined and no money moved. The transfer may still fail over. */
    record AttemptFailed(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, String providerCode, String reason
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.attempt_failed";
        }
    }

    record OutcomeUnknown(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, String providerCode, String reason
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.outcome_unknown";
        }
    }

    /** A provider that had reported a failure now says it may have paid, too late to act on it. */
    record OutcomeDisputed(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, String providerCode
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.outcome_disputed";
        }
    }

    /** Staff found out which answer was true, after the transfer's own money had been settled. */
    record DisputeResolved(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            UUID attemptId, String providerCode, boolean paid, String evidence
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.dispute_resolved";
        }
    }

    /** A status check ran and the outcome is still open. */
    record StatusChecked(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.status_checked";
        }
    }

    /** {@code attemptId} is null for an internal transfer, which has no provider attempt. */
    record TransferCompleted(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt,
            Money amount, UUID attemptId
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.completed";
        }
    }

    record TransferFailed(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, String reason
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.failed";
        }
    }

    record FundsReleased(
            UUID eventId, UUID aggregateId, long aggregateVersion, Instant occurredAt, Money amount
    ) implements TransferEvent {
        @Override
        public String type() {
            return "transfer.funds_released";
        }
    }
}
