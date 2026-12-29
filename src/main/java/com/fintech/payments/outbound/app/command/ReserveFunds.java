package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Records a hold the ledger has already confirmed. */
public final class ReserveFunds implements Command<UUID, Transfer> {
    private final TransferRepository transfers;
    private final Clock clock;

    public ReserveFunds(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, UUID transferId, UnitOfWork uow) {
        var transfer = transfers.get(transferId);
        if (transfer.state() != TransferState.VALIDATED) {
            return transfer;
        }
        var reserved = uow.save(transfer.reserveFunds(clock.instant()));
        OutboundProjections.of(reserved).forEach(uow::enqueue);
        return reserved;
    }
}
