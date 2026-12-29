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

/** Claims the next attempt at a failed return. Only the caller that gets {@code Applied} may send it. */
public final class RetryReturn implements Command<RetryReturn.Params, DecisionResult> {
    public record Params(UUID creditId, long expectedVersion) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public RetryReturn(IncomingCreditRepository credits, Clock clock) {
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
        var again = uow.save(credit.retryReturn(clock.instant()));
        InboundProjections.of(again).forEach(uow::enqueue);
        return new DecisionResult.Applied(again);
    }
}
