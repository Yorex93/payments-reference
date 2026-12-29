package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Records that the provider still does not know. The hold and the open attempt stay. */
public final class NoteStatusCheck implements Command<UUID, Transfer> {
    private final TransferRepository transfers;
    private final Clock clock;

    public NoteStatusCheck(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, UUID transferId, UnitOfWork uow) {
        var transfer = transfers.get(transferId);
        if (transfer.state() != TransferState.UNKNOWN && transfer.state() != TransferState.PENDING) {
            return transfer;
        }
        var noted = uow.save(transfer.noteStatusCheck(clock.instant()));
        OutboundProjections.of(noted).forEach(uow::enqueue);
        return noted;
    }
}
