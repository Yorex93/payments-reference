package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.providers.spi.ReturnStrategyCatalog;
import com.fintech.payments.shared.Longest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Finds the credits that wait for a person, for the staff queue and for alerts. It changes nothing. */
public final class CreditsNeedingAttention {
    private static final Set<IncomingCreditState> CANDIDATES = EnumSet.of(IncomingCreditState.RECEIVED,
            IncomingCreditState.SCREENING, IncomingCreditState.AWAITING_ACCEPTANCE, IncomingCreditState.IN_REVIEW, IncomingCreditState.BLOCKED, IncomingCreditState.RETURN_PENDING);

    private final IncomingCreditRepository credits;
    private final ReturnStrategyCatalog returns;
    private final Clock clock;
    private final Duration recoverAfter;
    private final Duration reviewWithin;
    private final Duration stuckAfter;

    /**
     * @param recoverAfter how long until a worker can no longer be busy with a credit
     * @param reviewWithin how long staff, an account lookup, or a payout may take
     * @param stuckAfter   how long a step that needs none of them may take, retries included
     */
    public CreditsNeedingAttention(
            IncomingCreditRepository credits, ReturnStrategyCatalog returns, Clock clock, Duration recoverAfter, Duration reviewWithin,
            Duration stuckAfter
    ) {
        this.credits = credits;
        this.returns = returns;
        this.clock = clock;
        this.recoverAfter = recoverAfter;
        this.reviewWithin = reviewWithin;
        this.stuckAfter = stuckAfter;
    }

    /** Longest waiting first. */
    public List<CreditAttention> list(int limit) {
        var found = new Longest<>(limit, Comparator.comparing(CreditAttention::since));
        credits.eachIdleCredit(CANDIDATES, clock.instant(), credit -> find(credit).ifPresent(found::add));
        return found.sorted();
    }

    public Map<CreditAttention.Reason, Long> overdue() {
        var counts = new EnumMap<CreditAttention.Reason, Long>(CreditAttention.Reason.class);
        var shortest = Collections.min(List.of(recoverAfter, reviewWithin, stuckAfter));
        credits.eachIdleCredit(CANDIDATES, clock.instant().minus(shortest), credit -> find(credit)
                .filter(CreditAttention::overdue)
                .ifPresent(attention -> counts.merge(attention.reason(), 1L, Long::sum)));
        return counts;
    }

    private Optional<CreditAttention> find(IncomingCredit credit) {
        return switch (credit.state()) {
            case RECEIVED -> of(credit, CreditAttention.Reason.NO_ACCOUNT, idleFor(credit, reviewWithin));
            case IN_REVIEW -> of(credit, CreditAttention.Reason.IN_REVIEW, idleFor(credit, reviewWithin));
            case BLOCKED -> of(credit, CreditAttention.Reason.BLOCKED, idleFor(credit, reviewWithin));
            case RETURN_PENDING -> pendingReturn(credit);
            case SCREENING -> stuckSince(credit, credit.updatedAt());
            case AWAITING_ACCEPTANCE -> stuckSince(credit, credit.acceptanceDeadline());
            case CREDITED, RETURNED -> Optional.empty();
        };
    }

    private Optional<CreditAttention> pendingReturn(IncomingCredit credit) {
        var creditReturn = credit.creditReturn();
        if (creditReturn.state() == CreditReturnState.FAILED) {
            return creditReturn.retryAt() == null ? of(credit, CreditAttention.Reason.RETURN_FAILED, true) : Optional.empty();
        }
        if (creditReturn.state() == CreditReturnState.FUNDING) {
            return stuckSince(credit, credit.updatedAt());
        }
        // A sent return may take the scheme a while. An interrupted one stays that way, unless
        // recovery can repeat it.
        var settling = creditReturn.state() == CreditReturnState.SUBMITTED || returns.forMarket(credit.market()).repeatable();
        return idleFor(credit, settling ? reviewWithin : recoverAfter)
                ? of(credit, CreditAttention.Reason.RETURN_UNCLEAR, true)
                : Optional.empty();
    }

    private Optional<CreditAttention> stuckSince(IncomingCredit credit, Instant since) {
        return since.plus(stuckAfter).isAfter(clock.instant()) ? Optional.empty()
                : Optional.of(new CreditAttention(credit.id(), credit.version(), CreditAttention.Reason.STUCK, since, true));
    }

    private boolean idleFor(IncomingCredit credit, Duration time) {
        return !credit.updatedAt().plus(time).isAfter(clock.instant());
    }

    private static Optional<CreditAttention> of(IncomingCredit credit, CreditAttention.Reason reason, boolean overdue) {
        return Optional.of(new CreditAttention(credit.id(), credit.version(), reason, credit.updatedAt(), overdue));
    }
}
