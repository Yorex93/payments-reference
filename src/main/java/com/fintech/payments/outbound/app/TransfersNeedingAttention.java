package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.shared.Longest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Finds the transfers that wait for a person, for the staff queue and for alerts. Age counts
 * from when the attempt was sent, because every status check changes the transfer. It changes nothing.
 */
public final class TransfersNeedingAttention {
    private static final Set<TransferState> NO_ANSWER = EnumSet.of(TransferState.SUBMITTED, TransferState.UNKNOWN);
    private static final Set<TransferState> NOT_CONFIRMED = EnumSet.of(TransferState.PENDING);

    /** {@code SUBMITTED} counts between two providers, when no attempt is open. */
    private static final Set<TransferState> OUR_STEPS = EnumSet.of(
            TransferState.VALIDATED, TransferState.FUNDS_RESERVED, TransferState.SUBMITTED, TransferState.FAILED);

    private final TransferRepository transfers;
    private final Clock clock;
    private final Duration reviewWithin;
    private final Duration confirmWithin;
    private final Duration stuckAfter;

    /**
     * @param reviewWithin  how long a provider may leave us without an answer
     * @param confirmWithin how long a provider that accepted a payment may take to confirm it
     * @param stuckAfter    how long a step that needs no provider may take, retries included
     */
    public TransfersNeedingAttention(TransferRepository transfers, Clock clock, Duration reviewWithin, Duration confirmWithin,
                                     Duration stuckAfter) {
        this.transfers = transfers;
        this.clock = clock;
        this.reviewWithin = reviewWithin;
        this.confirmWithin = confirmWithin;
        this.stuckAfter = stuckAfter;
    }

    /** Longest waiting first. */
    public List<TransferAttention> list(int limit) {
        var found = new Longest<>(limit, Comparator.comparing(TransferAttention::since));
        each(found::add);
        return found.sorted();
    }

    public Map<TransferAttention.Reason, Long> overdue() {
        var counts = new EnumMap<TransferAttention.Reason, Long>(TransferAttention.Reason.class);
        each(attention -> counts.merge(attention.reason(), 1L, Long::sum));
        return counts;
    }

    private void each(Consumer<TransferAttention> action) {
        waiting(NO_ANSWER, reviewWithin, action);
        waiting(NOT_CONFIRMED, confirmWithin, action);
        transfers.eachIdleTransfer(OUR_STEPS, clock.instant().minus(stuckAfter), transfer -> {
            if (!transfer.hasOpenAttempt()) {
                action.accept(new TransferAttention(transfer.id(), null, null, TransferAttention.Reason.STUCK, transfer.updatedAt()));
            }
        });
        transfers.eachDisputed(transfer -> {
            transfer.attempts().stream()
                    .filter(attempt -> attempt.state() == AttemptState.DISPUTED)
                    .forEach(attempt -> action.accept(
                            of(transfer, attempt, attempt.updatedAt())));
        });
    }

    private void waiting(Set<TransferState> states, Duration allowed, Consumer<TransferAttention> action) {
        var sentBefore = clock.instant().minus(allowed);
        // A transfer is older than its attempts, so this finds all of them and the filter drops recent failovers.
        transfers.eachOpenSince(states, sentBefore, transfer -> {
            transfer.openAttempt()
                    .filter(attempt -> !attempt.createdAt().isAfter(sentBefore))
                    .ifPresent(attempt -> action.accept(of(transfer, attempt, attempt.createdAt())));
        });
    }

    private static TransferAttention of(Transfer transfer, Attempt attempt, Instant since) {
        return new TransferAttention(transfer.id(), attempt.id(), attempt.providerCode(), TransferAttention.Reason.of(attempt), since);
    }
}
