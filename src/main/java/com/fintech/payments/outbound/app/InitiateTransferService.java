package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

import java.time.Duration;
import java.util.UUID;

/** Plain-Java confirm use case. */
public final class InitiateTransferService implements InitiateTransferUseCase {
    private final TransferFlow flow;

    public InitiateTransferService(TransferFlow flow) {
        this.flow = flow;
    }

    @Override
    public Transfer initiate(ConfirmCommand command) {
        return initiate(command, null);
    }

    @Override
    public Transfer initiate(ConfirmCommand command, Duration userWaitBudget) {
        return flow.confirm(command, userWaitBudget, Commands.caller(new Principal.ApiClient(command.callerId())));
    }

    @Override
    public Transfer awaitDetached(UUID transferId) {
        return flow.awaitDetached(transferId);
    }
}
