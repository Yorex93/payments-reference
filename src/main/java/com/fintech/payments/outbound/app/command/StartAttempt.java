package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * Commits the {@code SENDING} attempt before the provider is called. Only a caller that
 * gets a transfer back may send; empty means another worker got there first.
 */
public final class StartAttempt implements Command<StartAttempt.Params, Optional<Transfer>> {
    /** {@code attemptsSeen} ties the route to the attempts it was chosen from. */
    public record Params(UUID transferId, int attemptsSeen, RoutingDecision route) {
    }

    private final TransferRepository transfers;
    private final Clock clock;

    public StartAttempt(TransferRepository transfers, Clock clock) {
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Optional<Transfer> run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        if (!transfer.readyToSend() || transfer.attempts().size() != params.attemptsSeen()) {
            return Optional.empty();
        }
        var sending = uow.save(transfer.beginAttempt(params.route(), clock.instant()));
        OutboundProjections.of(sending).forEach(uow::enqueue);
        return Optional.of(sending);
    }
}
