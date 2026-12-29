package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** Records escrow the ledger has already confirmed, and asks the merchant to decide. */
public final class AwaitAcceptance implements Command<AwaitAcceptance.Params, IncomingCredit> {
    public record Params(UUID creditId, Instant deadline) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public AwaitAcceptance(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        if (credit.state() != IncomingCreditState.SCREENING) {
            return credit;
        }
        var waiting = uow.save(credit.awaitAcceptance(params.deadline(), LedgerKeys.escrow(credit.id()), clock.instant()));
        uow.enqueue(new OutboxIntent.AcceptanceRequested(
                waiting.id(), waiting.destinationAccountRef(), waiting.amount(), waiting.acceptanceDeadline()));
        InboundProjections.of(waiting).forEach(uow::enqueue);
        return waiting;
    }
}
