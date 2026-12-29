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
import java.util.UUID;

/** Parks a credit that screening wants a person to look at, with its money in escrow. */
public final class SendToReview implements Command<UUID, IncomingCredit> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public SendToReview(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, UUID creditId, UnitOfWork uow) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.SCREENING) {
            return credit;
        }
        var review = uow.save(credit.inReview(LedgerKeys.escrow(credit.id()), clock.instant()));
        uow.enqueue(new OutboxIntent.Escrow(review.id(), review.amount(), review.escrowRef()));
        InboundProjections.of(review).forEach(uow::enqueue);
        return review;
    }
}
