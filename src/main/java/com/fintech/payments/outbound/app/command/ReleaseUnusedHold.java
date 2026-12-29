package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.util.UUID;

/**
 * Gives back a hold that was placed while another worker rejected the transfer. Through the
 * outbox, because nothing looks at a rejected transfer again if a direct release fails.
 */
public final class ReleaseUnusedHold implements Command<UUID, Void> {
    private final TransferRepository transfers;

    public ReleaseUnusedHold(TransferRepository transfers) {
        this.transfers = transfers;
    }

    @Override
    public Void run(Caller caller, UUID transferId, UnitOfWork uow) {
        var transfer = transfers.get(transferId);
        if (transfer.state() == TransferState.REJECTED) {
            uow.enqueue(new OutboxIntent.ReleaseHold(
                    transfer.id(), transfer.amount(), transfer.sourceAccountId(), LedgerKeys.release(transfer.id())));
        }
        return null;
    }
}
