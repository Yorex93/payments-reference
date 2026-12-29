package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.HandleProviderCallbackUseCase;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.Principal;

import java.util.Comparator;

/**
 * Plain-Java callback use case. Matching uses our provider reference. What a repeated or late
 * callback means for a closed attempt is decided by {@code RecordOutcome}.
 */
public final class HandleProviderCallbackService implements HandleProviderCallbackUseCase {
    private final TransferFlow flow;
    private final TransferRepository transfers;

    public HandleProviderCallbackService(TransferFlow flow, TransferRepository transfers) {
        this.flow = flow;
        this.transfers = transfers;
    }

    @Override
    public Transfer handle(ProviderCallbackCommand command) {
        var transfer = transfers.findByProviderReference(command.providerReference())
                .orElseThrow(() -> new NotFoundException("unknown provider reference " + command.providerReference()));
        var attempt = transfer.attempts().stream()
                .filter(candidate -> candidate.providerCode().equals(command.providerCode()))
                .max(Comparator.comparing(Attempt::open).thenComparing(Attempt::sequence))
                // Refused, so that it waits for staff: a provider we never asked knows something about this payment.
                .orElseThrow(() -> new NotFoundException("transfer " + transfer.id() + " was never sent to " + command.providerCode()));
        return flow.applyOutcome(transfer.id(), attempt.id(), command.outcome(),
                Commands.caller(new Principal.Provider(command.providerCode())));
    }
}
