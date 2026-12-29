package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Gives a credit the account that could not be found when it arrived. */
public final class MatchAccount implements Command<MatchAccount.Params, IncomingCredit> {
    public record Params(UUID creditId, ResolvedAccount account) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public MatchAccount(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, Params params, UnitOfWork uow) {
        var credit = credits.get(params.creditId());
        if (credit.state() != IncomingCreditState.RECEIVED) {
            return credit;
        }
        // Not projected yet, as in ReceiveCredit: screening decides what the customer sees.
        return uow.save(credit.enterScreening(params.account(), clock.instant()));
    }
}
