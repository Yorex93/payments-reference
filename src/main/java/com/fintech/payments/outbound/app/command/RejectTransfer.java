package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

/** Turns a transfer away before any funds are held. */
public final class RejectTransfer implements Command<RejectTransfer.Params, Transfer> {
    public record Params(UUID transferId, String reason) {
    }

    private final TransferRepository transfers;
    private final Clock clock;

    public RejectTransfer(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        if (transfer.state() != TransferState.VALIDATED) {
            return transfer;
        }
        var rejected = uow.save(transfer.reject(params.reason(), clock.instant()));
        OutboundProjections.of(rejected).forEach(uow::enqueue);
        return rejected;
    }
}
