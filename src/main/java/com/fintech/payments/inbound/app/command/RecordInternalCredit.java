package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.ports.InternalCreditNotice;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

/**
 * Records the recipient's side of a book transfer. The ledger moved the money when it
 * captured the hold. A redelivered notice finds the first record and changes nothing.
 */
public final class RecordInternalCredit implements Command<InternalCreditNotice, InternalCredit> {
    private final InternalCreditRepository credits;

    public RecordInternalCredit(InternalCreditRepository credits) {
        this.credits = credits;
    }

    @Override
    public InternalCredit run(Caller caller, InternalCreditNotice notice, UnitOfWork uow) {
        var existing = credits.findBySourceTransfer(notice.sourceTransferId());
        if (existing.isPresent()) {
            return existing.get();
        }
        var credit = uow.save(InternalCredit.record(
                notice.sourceTransferId(), notice.amount(), notice.market(), notice.destinationAccountRef(), notice.creditedAt()));
        InboundProjections.of(credit).forEach(uow::enqueue);
        return credit;
    }
}
