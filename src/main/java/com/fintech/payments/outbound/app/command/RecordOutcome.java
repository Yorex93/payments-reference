package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.ProviderOutcome;

import java.time.Clock;
import java.util.UUID;

/**
 * Records what a provider said, from a response, a callback, or a status query. The first
 * definite answer wins; a later one finds the attempt closed, so the hold cannot be captured
 * or released twice. A provider that reported a failure and then says it paid is believed if the
 * money is still held and nothing else could have paid. Any other contradiction is recorded as a
 * dispute for staff.
 */
public final class RecordOutcome implements Command<RecordOutcome.Params, Transfer> {
    public record Params(UUID transferId, UUID attemptId, ProviderOutcome outcome) {
    }

    private final TransferRepository transfers;
    private final Clock clock;

    public RecordOutcome(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Transfer run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        var attempt = transfer.attempt(params.attemptId());
        if (!attempt.open()) {
            if (!contradicts(transfer, attempt, params.outcome())) {
                return transfer;
            }
            if (!transfer.readyToSend()) {
                var ref = params.outcome() instanceof ProviderOutcome.Succeeded(var providerRef) ? providerRef : null;
                var disputed = uow.save(transfer.dispute(attempt.id(), params.outcome(), ref, clock.instant()));
                OutboundProjections.of(disputed).forEach(uow::enqueue);
                return disputed;
            }
        }
        return save(transfer.recordOutcome(attempt.id(), params.outcome(), clock.instant()), uow);
    }

    private static boolean contradicts(Transfer transfer, Attempt attempt, ProviderOutcome outcome) {
        return switch (attempt.state()) {
            case FAILED -> outcome.mayHavePaid();
            case SUCCEEDED -> transfer.settled() && outcome instanceof ProviderOutcome.Failed(var moneyMoved, _) && !moneyMoved;
            case SENDING, ACCEPTED, UNKNOWN, DISPUTED -> false;
        };
    }

    /** With what a finished transfer owes the ledger. */
    static Transfer save(Change<Transfer> change, UnitOfWork uow) {
        var recorded = uow.save(change);
        if (recorded.state() == TransferState.COMPLETED) {
            uow.enqueue(new OutboxIntent.CaptureHold(
                    recorded.id(), recorded.amount(), null, LedgerKeys.post(recorded.id())));
        }
        OutboundProjections.of(recorded).forEach(uow::enqueue);
        return recorded;
    }
}
