package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** The merchant takes the money. {@code Unchanged} means the deadline or another decision came first. */
public final class AcceptCredit implements Command<AcceptCredit.Params, DecisionResult> {
    /** {@code expectedVersion} is what the merchant was looking at when they decided. */
    public record Params(UUID creditId, long expectedVersion, String actor) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public AcceptCredit(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public DecisionResult run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        var stale = Decisions.stale(credit, params.expectedVersion(), IncomingCreditState.AWAITING_ACCEPTANCE);
        if (stale != null) {
            return stale;
        }
        var now = clock.instant();
        if (!now.isBefore(credit.acceptanceDeadline())) {
            return new DecisionResult.Unchanged(credit, "the deadline has passed, so the money goes back to the payer");
        }
        var accepted = uow.save(credit.accept(params.actor(), now));
        uow.enqueue(new OutboxIntent.Settle(
                accepted.id(), accepted.amount(), accepted.policy().settlementAccountRef(), LedgerKeys.settle(accepted.id())));
        InboundProjections.of(accepted).forEach(uow::enqueue);
        return new DecisionResult.Applied(accepted);
    }
}
