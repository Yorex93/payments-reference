package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;

import java.time.Clock;
import java.util.UUID;

/** Gives up when no provider is left, and asks the relay to release the hold. */
public final class FailTransfer implements Command<FailTransfer.Params, Transfer> {
    /** {@code attemptsSeen} stops this if another worker has started an attempt since the caller looked. */
    public record Params(UUID transferId, int attemptsSeen, String reason) {
    }

    private final TransferRepository transfers;
    private final Clock clock;

    public FailTransfer(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        if (!transfer.canBeGivenUp() || transfer.attempts().size() != params.attemptsSeen()) {
            return transfer;
        }
        return save(transfer.fail(params.reason(), clock.instant()), uow);
    }

    /** With the release that a failed transfer owes the ledger. */
    static Transfer save(Change<Transfer> change, UnitOfWork uow) {
        var failed = uow.save(change);
        uow.enqueue(new OutboxIntent.ReleaseHold(
                failed.id(), failed.amount(), failed.sourceAccountId(), LedgerKeys.release(failed.id())));
        OutboundProjections.of(failed).forEach(uow::enqueue);
        return failed;
    }
}
