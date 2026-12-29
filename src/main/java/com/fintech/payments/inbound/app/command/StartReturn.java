package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * Notes that a funded return is about to be sent. Only a caller that gets a credit back may send
 * it. Until this is stored a return has surely not left, so a ledger failure before it needs no person.
 */
public final class StartReturn implements Command<UUID, Optional<IncomingCredit>> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public StartReturn(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public Optional<IncomingCredit> run(Caller caller, UUID creditId, UnitOfWork uow) {
        var credit = credits.get(creditId);
        if (credit.state() != IncomingCreditState.RETURN_PENDING || credit.creditReturn().state() != CreditReturnState.FUNDING) {
            return Optional.empty();
        }
        return Optional.of(uow.save(credit.sendReturn(clock.instant())));
    }
}
