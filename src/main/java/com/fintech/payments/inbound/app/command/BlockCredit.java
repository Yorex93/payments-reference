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

/** Screening said no. The money waits in escrow, because giving it back may not be allowed either. */
public final class BlockCredit implements Command<UUID, IncomingCredit> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public BlockCredit(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, UUID creditId, UnitOfWork uow) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.SCREENING) {
            return credit;
        }
        var blocked = uow.save(credit.block(LedgerKeys.escrow(credit.id()), clock.instant()));
        uow.enqueue(new OutboxIntent.Escrow(blocked.id(), blocked.amount(), blocked.escrowRef()));
        InboundProjections.of(blocked).forEach(uow::enqueue);
        return blocked;
    }
}
