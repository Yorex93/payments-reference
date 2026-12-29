package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.command.BeginReturn;
import com.fintech.payments.inbound.app.command.CancelReturn;
import com.fintech.payments.inbound.app.command.RecordPayoutChange;
import com.fintech.payments.inbound.app.command.RecordReturn;
import com.fintech.payments.inbound.app.command.RetryReturn;
import com.fintech.payments.inbound.app.command.StartReturn;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxDrainer;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.providers.spi.ReturnStrategyCatalog;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.ProviderOutcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Gives money back to its payer, once.
 *
 * <ul>
 *   <li>The money is taken back before any payout starts, so the payout has funds and nobody else
 *       can spend them.</li>
 *   <li>It is sent again only after an attempt that definitely moved nothing.</li>
 *   <li>Every payout is remembered, because a provider can change its answer about any of them.</li>
 * </ul>
 */
public final class ReturnFlow {
    private final Commands commands;
    private final IncomingCreditRepository credits;
    private final CoreBankingPort ledger;
    private final OutboxDrainer drainer;
    private final ReturnStrategyCatalog returns;
    private final Clock clock;
    private final Duration recoverAfter;
    private final Duration sendWithin;

    private final BeginReturn beginReturn;
    private final StartReturn startReturn;
    private final RecordReturn recordReturn;
    private final RetryReturn retryReturn;
    private final RecordPayoutChange recordPayoutChange;
    private final CancelReturn cancelReturn;

    /**
     * @param recoverAfter how long a return must be idle before anybody else touches it
     * @param sendWithin   how old a started return may be when a market that cannot recognise a repeat is asked to pay it
     * @param retryAfter   the wait after each failed return. When it runs out, staff take over
     */
    public ReturnFlow(
            Commands commands,
            IncomingCreditRepository credits,
            CoreBankingPort ledger,
            OutboxDrainer drainer,
            ReturnStrategyCatalog returns,
            Clock clock,
            Duration recoverAfter,
            Duration sendWithin,
            List<Duration> retryAfter
    ) {
        this.commands = commands;
        this.credits = credits;
        this.ledger = ledger;
        this.drainer = drainer;
        this.returns = returns;
        this.clock = clock;
        this.recoverAfter = recoverAfter;
        this.sendWithin = sendWithin;
        this.beginReturn = new BeginReturn(credits, clock);
        this.startReturn = new StartReturn(credits, clock);
        this.recordReturn = new RecordReturn(credits, clock, retryAfter);
        this.retryReturn = new RetryReturn(credits, clock);
        this.recordPayoutChange = new RecordPayoutChange(credits, clock);
        this.cancelReturn = new CancelReturn(credits, clock);
    }

    public DecisionResult reject(UUID creditId, long expectedVersion, String reason, Caller caller) {
        return giveBack(creditId, expectedVersion, reason, IncomingCreditState.AWAITING_ACCEPTANCE, caller);
    }

    public DecisionResult expire(UUID creditId, long expectedVersion, Instant now, Caller caller) {
        var current = credits.get(creditId);
        if (current.acceptanceDeadline() != null && now.isBefore(current.acceptanceDeadline())) {
            return new DecisionResult.Unchanged(current, "deadline not reached");
        }
        return giveBack(creditId, expectedVersion, "ACCEPTANCE_TIMEOUT", IncomingCreditState.AWAITING_ACCEPTANCE, caller);
    }

    public DecisionResult requestReturn(UUID creditId, long expectedVersion, String reason, Caller caller) {
        return giveBack(creditId, expectedVersion, reason, IncomingCreditState.CREDITED, caller);
    }

    /** Staff send back a credit that screening stopped, that is for an account nobody has, or that was already paid out. */
    public DecisionResult giveBackHeld(UUID creditId, long expectedVersion, String reason, Caller caller) {
        var credit = credits.get(creditId);
        return credit.held() || credit.unmatched() || credit.state() == IncomingCreditState.CREDITED
                ? giveBack(creditId, expectedVersion, reason, credit.state(), caller)
                : new DecisionResult.Unchanged(credit, "state is " + credit.state());
    }

    /** Sends a failed return once more. The failure is definite, so this is safe in every market. */
    public DecisionResult retryReturn(UUID creditId, long expectedVersion, Caller caller) {
        var credit = credits.get(creditId);
        if (credit.version() == expectedVersion && credit.creditReturn() != null
                && credit.creditReturn().state() == CreditReturnState.FAILED) {
            // A provider may have changed its answer since, about any of the payouts.
            var latest = progress(credit);
            if (latest.isPresent() && !(latest.get().outcome() instanceof ProviderOutcome.Failed)) {
                var recorded = record(credit, latest.get(), false, caller);
                return recorded.state() == IncomingCreditState.RETURNED
                        ? new DecisionResult.Applied(recorded)
                        : new DecisionResult.Unchanged(recorded, "the failed payout may have been paid; resolve that transfer first");
            }
        }
        var claimed = run(retryReturn, new RetryReturn.Params(creditId, expectedVersion), caller);
        return claimed instanceof DecisionResult.Applied(var retried)
                ? new DecisionResult.Applied(sendBack(retried, returns.forMarket(retried.market()), caller))
                : claimed;
    }

    /** For a customer who has spent the money: the credit stays theirs, and whoever wanted it back hears no. */
    public DecisionResult cancelReturn(UUID creditId, long expectedVersion, Caller caller) {
        var credit = credits.get(creditId);
        if (credit.creditedAccount() == null || ledger.find(LedgerKeys.fundReturn(creditId)).isPresent()) {
            return new DecisionResult.Unchanged(credit, "the money of this return is set aside, so it has to go to the payer");
        }
        return run(cancelReturn, new CancelReturn.Params(creditId, expectedVersion), caller);
    }

    /**
     * Records what staff found out about a return that this market cannot report on, or that a
     * failed one was paid some other way. If nobody was paid, it is sent again on the usual schedule.
     */
    public DecisionResult resolveReturn(UUID creditId, long expectedVersion, boolean paid, String evidence, Caller caller) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.RETURN_PENDING || credit.version() != expectedVersion) {
            return new DecisionResult.Unchanged(credit, "state is " + credit.state() + ", version is " + credit.version());
        }
        var creditReturn = credit.creditReturn();
        if (creditReturn.state() == CreditReturnState.FUNDING) {
            return new DecisionResult.Unchanged(credit, "it has not been sent yet and will be");
        }
        var failed = creditReturn.state() == CreditReturnState.FAILED;
        if (failed ? !paid : returns.forMarket(credit.market()).repeatable()) {
            return new DecisionResult.Unchanged(credit, "the outcome of this return is known, or will be");
        }
        if (failed && progress(credit).filter(result -> !(result.outcome() instanceof ProviderOutcome.Failed)).isPresent()) {
            return new DecisionResult.Unchanged(credit, "a payout of it may have been paid; resolve that transfer first");
        }
        if (!failed && busy(credit)) {
            return new DecisionResult.Unchanged(credit, "a worker may still be sending it");
        }
        if (paid) {
            try {
                fund(credit); // mostly it was already, and the key makes this a check
            } catch (FundsRefusedException spent) {
                return new DecisionResult.Unchanged(credit, "the customer has spent the money: " + spent.reason());
            }
        }
        var mechanism = creditReturn.mechanism() == null ? "RESOLVED_BY_STAFF" : creditReturn.mechanism();
        var outcome = paid ? new ProviderOutcome.Succeeded(evidence) : new ProviderOutcome.Failed(false, evidence);
        var recorded = run(recordReturn, new RecordReturn.Params(creditId, creditReturn.attempts(),
                new ReturnResult(mechanism, null, creditReturn.schemeMessageType(), outcome), true), caller);
        return recorded.creditReturn().state() == (paid ? CreditReturnState.COMPLETED : CreditReturnState.FAILED)
                ? new DecisionResult.Applied(recorded)
                : new DecisionResult.Unchanged(recorded, "somebody else recorded it first");
    }

    /** Called by the relay, which delivers whatever this writes in its next pass. */
    void payoutChanged(OutboxIntent.ReturnPayoutChanged change, Caller caller) {
        commands.run(recordPayoutChange, change, caller);
    }

    /**
     * Continues a return whose worker died. It is sent again only where the market can tell a
     * repeat from a new one; elsewhere it needs a person.
     */
    IncomingCredit recover(IncomingCredit credit, Caller caller) {
        var creditReturn = credit.creditReturn();
        var strategy = returns.forMarket(credit.market());
        return switch (creditReturn.state()) {
            case FUNDING -> sendBack(credit, strategy, caller);
            case REQUESTED -> strategy.repeatable() ? sendBack(credit, strategy, caller) : credit;
            case SUBMITTED, UNKNOWN -> progress(credit)
                    .map(result -> record(credit, result, true, caller))
                    .orElse(credit);
            case FAILED -> creditReturn.retryAt() != null && !creditReturn.retryAt().isAfter(clock.instant())
                    ? retryReturn(credit.id(), credit.version(), caller).credit()
                    : credit;
            case COMPLETED, CANCELLED -> credit;
        };
    }

    /**
     * What became of the payouts so far: the one that was paid, else the one the return rests on if it
     * may still be, else an older one that may be, else the last failure. Empty where the market cannot say.
     */
    private Optional<ReturnResult> progress(IncomingCredit credit) {
        var strategy = returns.forMarket(credit.market());
        var current = credit.creditReturn().returnTransferId();
        var results = credit.creditReturn().payouts().all().stream().filter(payout -> payout.state() != ReturnPayouts.State.PAID)
                .map(payout -> strategy.progress(payout.transferId())).flatMap(Optional::stream).toList();
        var unclear = results.stream().filter(result -> !(result.outcome() instanceof ProviderOutcome.Failed)).toList();
        return unclear.stream().filter(result -> result.outcome() instanceof ProviderOutcome.Succeeded).findFirst()
                .or(() -> unclear.stream().filter(result -> result.returnTransferId().equals(current)).findFirst())
                .or(() -> unclear.stream().findFirst())
                .or(() -> results.isEmpty() ? Optional.empty() : Optional.of(results.getLast()));
    }

    /** Changed so recently that a worker may still be between two steps. */
    private boolean busy(IncomingCredit credit) {
        return credit.updatedAt().plus(recoverAfter).isAfter(clock.instant());
    }

    private DecisionResult giveBack(
            UUID creditId, long expectedVersion, String reason, IncomingCreditState required, Caller caller
    ) {
        var strategy = returns.forMarket(credits.get(creditId).market());
        var begun = run(beginReturn, new BeginReturn.Params(creditId, expectedVersion, reason, required), caller);
        if (!(begun.decision() instanceof DecisionResult.Applied(var pending))) {
            return begun.decision();
        }
        var cause = new Caller(caller.principal(), caller.correlationId(), begun.commandId());
        return new DecisionResult.Applied(sendBack(pending, strategy, cause));
    }

    private IncomingCredit sendBack(IncomingCredit pending, ReturnStrategy strategy, Caller caller) {
        ReturnResult result;
        var retry = true;
        try {
            fund(pending);
            if (pending.creditReturn().state() == CreditReturnState.FUNDING) {
                var started = commands.run(startReturn, pending.id(), caller);
                if (started.isEmpty()) {
                    return credits.get(pending.id());
                }
                if (!strategy.repeatable() && started.get().updatedAt().plus(sendWithin).isBefore(clock.instant())) {
                    // As with a transfer: only this worker may send it, and by now staff may have had it sent again.
                    return record(pending, new ReturnResult(null, null, null, new ProviderOutcome.Failed(false, "NOT_SENT_IN_TIME")), true, caller);
                }
            }
            result = Commands.causedBy(caller, () -> strategy.execute(new ReturnInstruction(
                    pending.id(),
                    pending.market(),
                    pending.amount(),
                    pending.payer(),
                    pending.stamp(),
                    LedgerAccounts.returnOf(pending.id()),
                    pending.creditReturn().reason(),
                    pending.creditReturn().attempts()
            )));
        } catch (FundsRefusedException refused) {
            // Nothing moved and nobody was paid. The customer has already spent the money, and
            // taking it on a later day would surprise them, so staff decide.
            retry = false;
            result = new ReturnResult(null, null, null, new ProviderOutcome.Failed(false, refused.reason()));
        }
        return record(pending, result, retry, caller);
    }

    private IncomingCredit record(IncomingCredit credit, ReturnResult result, boolean retry, Caller caller) {
        return run(recordReturn, new RecordReturn.Params(credit.id(), credit.creditReturn().attempts(), result, retry), caller);
    }

    private void fund(IncomingCredit credit) {
        postCreditFirst(credit);
        ledger.fundReturn(LedgerKeys.fundReturn(credit.id()), credit.id(), credit.amount(), credit.creditedAccount());
    }

    /**
     * The relay may not have posted what this return takes the money from, and a ledger would
     * then refuse. The keys are the relay's, so whichever comes second changes nothing.
     */
    private void postCreditFirst(IncomingCredit credit) {
        if (credit.escrowRef() == null) {
            var key = LedgerKeys.credit(credit.id());
            if (ledger.find(key).isEmpty()) {
                ledger.postInboundCredit(key, credit.id(), credit.amount(), credit.creditedAccount());
            }
            return;
        }
        if (ledger.find(credit.escrowRef()).isEmpty()) {
            ledger.escrow(credit.escrowRef(), credit.id(), credit.amount());
        }
        var settled = LedgerKeys.settle(credit.id());
        if (credit.creditedAccount() != null && ledger.find(settled).isEmpty()) {
            ledger.settle(settled, credit.id(), credit.amount(), credit.creditedAccount());
        }
    }

    private <P, R> R run(Command<P, R> command, P params, Caller caller) {
        var result = commands.run(command, params, caller);
        drainer.drain();
        return result;
    }
}
