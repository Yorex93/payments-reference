package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.ProviderOutcome;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Applies what the market said about a return. Anything but a clear success leaves the
 * credit {@code RETURN_PENDING}: the money may have moved, so nothing else may use it. A
 * failure that moved nothing is scheduled for another attempt until the schedule runs out.
 */
public final class RecordReturn implements Command<RecordReturn.Params, IncomingCredit> {
    /**
     * @param attempt the attempt this answers; an answer to an earlier one is ignored
     * @param retry   whether a failure may be tried again without asking anyone
     */
    public record Params(UUID creditId, int attempt, ReturnResult result, boolean retry) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;
    private final List<Duration> retryAfter;

    public RecordReturn(IncomingCreditRepository credits, Clock clock, List<Duration> retryAfter) {
        this.credits = credits;
        this.clock = clock;
        this.retryAfter = List.copyOf(retryAfter);
    }

    @Override
    public IncomingCredit run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        if (credit.state() != IncomingCreditState.RETURN_PENDING
                // A failure is final, except that it may turn out to have been paid after all.
                || (credit.creditReturn().state() == CreditReturnState.FAILED
                        && !(params.result().outcome() instanceof ProviderOutcome.Succeeded))
                || credit.creditReturn().attempts() != params.attempt()) {
            return credit;
        }
        var change = decide(credit, params);
        if (change.state().creditReturn().state() == credit.creditReturn().state()) {
            return credit; // asked again, and nothing has changed
        }
        var recorded = uow.save(change);
        if (recorded.state() == IncomingCreditState.RETURNED) {
            bookReturned(recorded, params.result().outcome() instanceof ProviderOutcome.Succeeded && params.result().returnTransferId() != null, uow);
        }
        InboundProjections.of(recorded).forEach(uow::enqueue);
        return recorded;
    }

    /**
     * @param captured the money left with the payout's own hold. Otherwise it is still in the return account
     */
    static void bookReturned(IncomingCredit returned, boolean captured, UnitOfWork uow) {
        if (!captured) {
            uow.enqueue(send(returned));
        }
        // One payment was the return. Any other was paid out of our pocket.
        returned.creditReturn().payouts().paidBesides(returned.creditReturn().returnTransferId())
                .forEach(payout -> uow.enqueue(new OutboxIntent.WriteOff(
                        payout, returned.amount(), LedgerKeys.writeOff(payout, returned.version()))));
    }

    static OutboxIntent send(IncomingCredit returned) {
        return new OutboxIntent.SendReturn(returned.id(), returned.amount(), LedgerKeys.sendReturn(returned.id(), returned.version()));
    }

    private Change<IncomingCredit> decide(IncomingCredit credit, Params params) {
        var result = params.result();
        var mechanism = result.mechanism();
        var transferId = result.returnTransferId();
        var message = result.schemeMessageType();
        var now = clock.instant();
        var payouts = credit.creditReturn().payouts();
        var paid = payouts.in(ReturnPayouts.State.PAID);
        var movedNothing = result.outcome() instanceof ProviderOutcome.Failed(var moneyMoved, _) && !moneyMoved;
        if (payouts.paid(transferId) || (movedNothing && !paid.isEmpty())) {
            // Staff found out before this answer came that the payer has the money, from this payout or an earlier one.
            var payout = payouts.paid(transferId) ? transferId : paid.getFirst();
            return credit.completeReturn(mechanism, payout, message, payout.toString(), now);
        }
        return switch (result.outcome()) {
            case ProviderOutcome.Succeeded done -> credit.completeReturn(mechanism, transferId, message, done.providerRef(), now);
            case ProviderOutcome.Accepted sent -> credit.markReturnSubmitted(mechanism, transferId, message, sent.providerRef(), now);
            case ProviderOutcome.Failed failed when !failed.moneyMoved() ->
                    credit.markReturnFailed(mechanism, transferId, message, params.retry() ? nextAttempt(credit, now) : null, now);
            case ProviderOutcome.Failed ignored -> credit.markReturnUnknown(mechanism, transferId, message, null, now);
            case ProviderOutcome.Unknown ignored -> credit.markReturnUnknown(mechanism, transferId, message, null, now);
        };
    }

    private Instant nextAttempt(IncomingCredit credit, Instant now) {
        var attempts = credit.creditReturn().attempts();
        return attempts > retryAfter.size() ? null : now.plus(retryAfter.get(attempts - 1));
    }
}
