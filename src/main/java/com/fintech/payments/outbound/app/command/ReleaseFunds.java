package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Records a release the ledger has already confirmed. */
public final class ReleaseFunds implements Command<UUID, Transfer> {
    private final TransferRepository transfers;
    private final Clock clock;

    public ReleaseFunds(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, UUID transferId, UnitOfWork uow) {
        var transfer = transfers.get(transferId);
        if (transfer.state() != TransferState.FAILED) {
            return transfer;
        }
        var released = uow.save(transfer.releaseFunds(clock.instant()));
        OutboundProjections.of(released).forEach(uow::enqueue);
        return released;
    }
}
