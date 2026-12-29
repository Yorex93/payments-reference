package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.IngressConflictException;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;

/**
 * Records a notification once. A repeat, found first or lost to a race on the ingress key,
 * returns the credit already stored. A credit for an unknown account waits in escrow, still
 * {@code RECEIVED}, until {@link MatchAccount} finds the account or staff give it back.
 */
public final class ReceiveCredit implements Command<ReceiveCredit.Params, ReceiveCredit.Result> {
    /** {@code account} is null when the destination is not one of ours. */
    public record Params(ReceiveCommand notification, ResolvedAccount account) {
    }

    public record Result(IncomingCredit credit, boolean created) {
    }

    private final IncomingCreditRepository credits;
    private final Clock clock;

    public ReceiveCredit(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public Result run(Caller caller, Params params, UnitOfWork uow) {
        var notification = params.notification();
        var existing = credits.findByIngress(notification.provider(), notification.providerRef());
        if (existing.isPresent()) {
            requireSamePayment(existing.get(), notification);
            return new Result(existing.get(), false);
        }
        var received = IncomingCredit.receive(
                notification.market(),
                notification.method(),
                notification.provider(),
                notification.providerRef(),
                notification.amount(),
                notification.payer(),
                notification.destinationAccountRef(),
                notification.stamp(),
                notification.receivedAt() == null ? clock.instant() : notification.receivedAt()
        );
        if (params.account() == null) {
            return new Result(HoldUnmatched.hold(received, clock.instant(), uow), true);
        }
        // Not projected yet: the customer sees the payment once screening has decided.
        return new Result(uow.save(received.then(credit -> credit.enterScreening(params.account(), clock.instant()))), true);
    }

    private static void requireSamePayment(IncomingCredit stored, ReceiveCommand repeated) {
        if (stored.market() != repeated.market() || !stored.amount().equals(repeated.amount())
                || !stored.payer().equals(repeated.payer())
                || !stored.destinationAccountRef().equals(repeated.destinationAccountRef())) {
            throw new IngressConflictException();
        }
    }
}
