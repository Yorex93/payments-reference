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

/** Credits an account that needs no merchant decision. */
public final class CreditBeneficiary implements Command<UUID, IncomingCredit> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public CreditBeneficiary(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, UUID creditId, UnitOfWork uow) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.SCREENING) {
            return credit;
        }
        var credited = uow.save(credit.credit(clock.instant()));
        uow.enqueue(credited.escrowRef() == null
                ? new OutboxIntent.PostCredit(
                        credited.id(), credited.amount(), credited.beneficiaryAccountId(), LedgerKeys.credit(credited.id()))
                // Its account was found late, so the money is in escrow and must not come from outside again.
                : new OutboxIntent.Settle(
                        credited.id(), credited.amount(), credited.payoutAccount(), LedgerKeys.settle(credited.id())));
        InboundProjections.of(credited).forEach(uow::enqueue);
        return credited;
    }
}
