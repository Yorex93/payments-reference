package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Escrows a credit that was stored without an account before {@link ReceiveCredit} did so
 * itself. Until then its money is not in the ledger and staff cannot give it back.
 */
public final class HoldUnmatched implements Command<UUID, IncomingCredit> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public HoldUnmatched(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, UUID creditId, UnitOfWork uow) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.RECEIVED || credit.unmatched()) {
            return credit;
        }
        var held = uow.save(credit.holdUnmatched(LedgerKeys.escrow(credit.id()), clock.instant()));
        owe(held, uow);
        return held;
    }

    static IncomingCredit hold(Change<IncomingCredit> received, Instant now, UnitOfWork uow) {
        var held = uow.save(received.then(credit -> credit.holdUnmatched(LedgerKeys.escrow(credit.id()), now)));
        owe(held, uow);
        return held;
    }

    private static void owe(IncomingCredit held, UnitOfWork uow) {
        uow.enqueue(new OutboxIntent.Escrow(held.id(), held.amount(), held.escrowRef()));
        InboundProjections.of(held).forEach(uow::enqueue);
    }
}
