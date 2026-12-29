package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;

import java.time.Clock;

/**
 * Staff found out that a payout of a return was paid after it had failed, or was not paid after it
 * had been. A return is paid once: the first payment known is the return, and any other is our loss.
 * Told twice, it changes nothing the second time.
 */
public final class RecordPayoutChange implements Command<OutboxIntent.ReturnPayoutChanged, IncomingCredit> {
    private final IncomingCreditRepository credits;
    private final Clock clock;

    public RecordPayoutChange(IncomingCreditRepository credits, Clock clock) {
        this.credits = credits;
        this.clock = clock;
    }

    @Override
    public IncomingCredit run(Caller caller, OutboxIntent.ReturnPayoutChanged change, UnitOfWork uow) {
        var credit = credits.get(LedgerAccounts.creditOf(change.returnAccount()));
        if (credit.creditReturn().payouts().paid(change.transferId()) == change.paid()) {
            return credit; // told before, or it had not heard of the first answer either
        }
        return change.paid() ? paid(credit, change, uow) : unpaid(credit, change, uow);
    }

    private IncomingCredit paid(IncomingCredit credit, OutboxIntent.ReturnPayoutChanged change, UnitOfWork uow) {
        var payout = change.transferId();
        var creditReturn = credit.creditReturn();
        if (credit.state() == IncomingCreditState.RETURNED) {
            // Remembered too: should the payout that counted come back, the payer still has this one.
            var noted = saved(credit.notePaid(payout, clock.instant()), uow);
            uow.enqueue(new OutboxIntent.WriteOff(payout, change.amount(), LedgerKeys.writeOff(payout, noted.version())));
            return noted;
        }
        if (creditReturn.mayBeOnItsWay() && !payout.equals(creditReturn.returnTransferId())) {
            return saved(credit.notePaid(payout, clock.instant()), uow);
        }
        var returned = saved(credit.completeReturn(creditReturn.mechanism(), payout, null,
                change.attemptId().toString(), clock.instant()), uow);
        RecordReturn.bookReturned(returned, false, uow);
        return returned;
    }

    private IncomingCredit unpaid(IncomingCredit credit, OutboxIntent.ReturnPayoutChanged change, UnitOfWork uow) {
        var payout = change.transferId();
        var now = clock.instant();
        if (credit.state() != IncomingCreditState.RETURNED) {
            return saved(credit.noteUnpaid(payout, now), uow); // nothing was booked for it yet
        }
        if (!payout.equals(credit.creditReturn().returnTransferId())) {
            var noted = saved(credit.noteUnpaid(payout, now), uow);
            uow.enqueue(new OutboxIntent.ReverseWriteOff(payout, change.amount(), LedgerKeys.reverseWriteOff(payout, noted.version())));
            return noted;
        }
        var alsoPaid = credit.creditReturn().payouts().paidBesides(payout);
        if (alsoPaid.isEmpty()) {
            var reopened = saved(credit.reopenReturn(now), uow);
            if (!change.refunded()) {
                uow.enqueue(new OutboxIntent.ReverseSendReturn(
                        reopened.id(), reopened.amount(), LedgerKeys.reverseSendReturn(reopened.id(), reopened.version())));
            }
            return reopened;
        }
        // The payer still has another payment. It was booked as our loss and is now the return.
        var other = alsoPaid.getFirst();
        var returned = saved(credit.returnedBy(other, now), uow);
        uow.enqueue(new OutboxIntent.ReverseWriteOff(other, returned.amount(), LedgerKeys.reverseWriteOff(other, returned.version())));
        if (change.refunded()) {
            uow.enqueue(RecordReturn.send(returned));
        }
        return returned;
    }

    private static IncomingCredit saved(Change<IncomingCredit> change, UnitOfWork uow) {
        var saved = uow.save(change);
        InboundProjections.of(saved).forEach(uow::enqueue);
        return saved;
    }
}
