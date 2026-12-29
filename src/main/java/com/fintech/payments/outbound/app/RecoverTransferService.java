package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.RecoverTransferUseCase;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

import java.util.UUID;

public final class RecoverTransferService implements RecoverTransferUseCase {
    private final TransferFlow flow;

    public RecoverTransferService(TransferFlow flow) {
        this.flow = flow;
    }

    @Override
    public Transfer recover(UUID transferId) {
        return flow.recover(transferId, Commands.caller(new Principal.SystemJob("recovery")));
    }
}
