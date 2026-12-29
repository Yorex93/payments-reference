package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Staff overrule screening. The credit goes to its owner, or to the merchant for a decision.
 * Either way the money comes out of escrow, never from outside a second time.
 */
public final class ReleaseHeldCredit implements Command<ReleaseHeldCredit.Params, DecisionResult> {
    /** @param acceptanceDeadline used only if a merchant still has to accept */
    public record Params(UUID creditId, long expectedVersion, String actor, String reason, Instant acceptanceDeadline) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public ReleaseHeldCredit(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public DecisionResult run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        if (!credit.held()) {
            return new DecisionResult.Unchanged(credit, "state is " + credit.state());
        }
        var stale = Decisions.stale(credit, params.expectedVersion(), credit.state());
        if (stale != null) {
            return stale;
        }
        var now = clock.instant();
        var cleared = credit.clearHold(params.actor(), params.reason(), now);
        IncomingCredit released;
        if (credit.policy().acceptance() == AcceptanceRequirement.NONE) {
            released = uow.save(cleared.then(allowed -> allowed.credit(now)));
            uow.enqueue(new OutboxIntent.Settle(
                    released.id(), released.amount(), released.payoutAccount(), LedgerKeys.settle(released.id())));
        } else {
            released = uow.save(cleared.then(allowed -> allowed.awaitAcceptance(params.acceptanceDeadline(), allowed.escrowRef(), now)));
            uow.enqueue(new OutboxIntent.AcceptanceRequested(
                    released.id(), released.destinationAccountRef(), released.amount(), released.acceptanceDeadline()));
        }
        InboundProjections.of(released).forEach(uow::enqueue);
        return new DecisionResult.Applied(released);
    }
}
