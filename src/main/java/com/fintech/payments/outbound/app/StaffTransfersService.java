package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.port.StaffTransfersUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

import java.util.List;

public final class StaffTransfersService implements StaffTransfersUseCase {
    private final TransferFlow flow;
    private final TransfersNeedingAttention attention;

    public StaffTransfersService(TransferFlow flow, TransfersNeedingAttention attention) {
        this.flow = flow;
        this.attention = attention;
    }

    @Override
    public List<TransferAttention> attention(int limit) {
        return attention.list(limit);
    }

    @Override
    public TransferDecision resolve(ResolveAttemptCommand command) {
        return flow.resolveAttempt(command, Commands.caller(new Principal.Staff(command.actor())));
    }
}
