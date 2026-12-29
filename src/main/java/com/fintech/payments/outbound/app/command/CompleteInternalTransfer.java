package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.InternalCreditNotice;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/**
 * Completes a book transfer, which has no provider. The ledger moves the hold straight to
 * the recipient, and inbound records their side; both are delivered by the relay.
 */
public final class CompleteInternalTransfer implements Command<CompleteInternalTransfer.Params, Transfer> {
    /** @param recipient our account that gets the money, or null if it no longer exists */
    public record Params(UUID transferId, String recipient) {
    }

    private final TransferRepository transfers;
    private final Clock clock;

    public CompleteInternalTransfer(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        if (transfer.state() != TransferState.FUNDS_RESERVED) {
            return transfer;
        }
        var recipient = params.recipient();
        if (recipient == null) {
            return FailTransfer.save(transfer.fail("RECIPIENT_NOT_OURS", clock.instant()), uow);
        }
        var completed = uow.save(transfer.completeInternal(clock.instant()));
        uow.enqueue(new OutboxIntent.CaptureHold(
                completed.id(), completed.amount(), recipient, LedgerKeys.post(completed.id())));
        uow.enqueue(new OutboxIntent.RecordInternalCredit(new InternalCreditNotice(
                completed.id(), recipient, completed.amount(), completed.market(), completed.updatedAt())));
        OutboundProjections.of(completed).forEach(uow::enqueue);
        return completed;
    }
}
