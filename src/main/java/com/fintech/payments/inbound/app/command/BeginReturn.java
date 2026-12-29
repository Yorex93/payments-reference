package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/**
 * Claims the credit for a return. Only the caller that gets {@code Applied} may move money.
 */
public final class BeginReturn implements Command<BeginReturn.Params, BeginReturn.Result> {
    public record Params(UUID creditId, long expectedVersion, String reason, IncomingCreditState required) {
    }

    /** {@code commandId} lets the payout name the decision that caused it. */
    public record Result(DecisionResult decision, UUID commandId) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public BeginReturn(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public Result run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        var commandId = Commands.current().commandId();
        var stale = Decisions.stale(credit, params.expectedVersion(), params.required());
        if (stale != null) {
            return new Result(stale, commandId);
        }
        var pending = uow.save(credit.beginReturn(params.reason(), clock.instant()));
        InboundProjections.of(pending).forEach(uow::enqueue);
        return new Result(new DecisionResult.Applied(pending), commandId);
    }
}
