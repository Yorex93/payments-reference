package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.StaffCreditsUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Principal;

import java.util.List;

public final class StaffCreditsService implements StaffCreditsUseCase {
    private final IncomingCreditFlow flow;
    private final ReturnFlow returns;
    private final CreditsNeedingAttention attention;

    public StaffCreditsService(IncomingCreditFlow flow, ReturnFlow returns, CreditsNeedingAttention attention) {
        this.flow = flow;
        this.returns = returns;
        this.attention = attention;
    }

    @Override
    public List<CreditAttention> attention(int limit) {
        return attention.list(limit);
    }

    @Override
    public DecisionResult release(StaffDecisionCommand command) {
        return flow.release(command.creditId(), command.expectedVersion(), command.actor(), command.reason(), staff(command.actor()));
    }

    @Override
    public DecisionResult giveBack(StaffDecisionCommand command) {
        return returns.giveBackHeld(command.creditId(), command.expectedVersion(), command.reason(), staff(command.actor()));
    }

    @Override
    public DecisionResult retryReturn(StaffDecisionCommand command) {
        return returns.retryReturn(command.creditId(), command.expectedVersion(), staff(command.actor()));
    }

    @Override
    public DecisionResult cancelReturn(StaffDecisionCommand command) {
        return returns.cancelReturn(command.creditId(), command.expectedVersion(), staff(command.actor()));
    }

    @Override
    public DecisionResult resolveReturn(ResolveReturnCommand command) {
        return returns.resolveReturn(command.creditId(), command.expectedVersion(), command.paid(), command.evidence(), staff(command.actor()));
    }

    private static Caller staff(String actor) {
        return Commands.caller(new Principal.Staff(actor));
    }
}
