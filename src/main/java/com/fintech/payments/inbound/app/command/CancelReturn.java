package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Gives up a failed return whose money was never taken back, so the credit is the customer's again. */
public final class CancelReturn implements Command<CancelReturn.Params, DecisionResult> {
    public record Params(UUID creditId, long expectedVersion) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public CancelReturn(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public DecisionResult run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        var stale = Decisions.stale(credit, params.expectedVersion(), IncomingCreditState.RETURN_PENDING);
        if (stale != null) {
            return stale;
        }
        if (credit.creditReturn().state() != CreditReturnState.FAILED) {
            return new DecisionResult.Unchanged(credit, "return is " + credit.creditReturn().state());
        }
        var cancelled = uow.save(credit.cancelReturn(clock.instant()));
        InboundProjections.of(cancelled).forEach(uow::enqueue);
        return new DecisionResult.Applied(cancelled);
    }
}
