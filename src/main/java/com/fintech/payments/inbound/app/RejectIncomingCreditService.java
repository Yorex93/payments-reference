package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.RejectIncomingCreditUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

/**
 * Plain-Java merchant-reject use case. A lost race returns {@code Unchanged} and does
 * not start a second return.
 */
public final class RejectIncomingCreditService implements RejectIncomingCreditUseCase {
    private final ReturnFlow flow;

    public RejectIncomingCreditService(ReturnFlow flow) {
        this.flow = flow;
    }

    @Override
    public DecisionResult reject(RejectIncomingCreditCommand command) {
        return flow.reject(command.creditId(), command.expectedVersion(), command.reason(),
                Commands.caller(command.actor() == null ? Principal.Merchant.UNIDENTIFIED : new Principal.Merchant(command.actor())));
    }
}
