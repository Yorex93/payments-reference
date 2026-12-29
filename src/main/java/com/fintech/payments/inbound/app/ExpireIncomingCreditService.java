package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.ExpireIncomingCreditUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

/**
 * Plain-Java acceptance-timeout use case. The scheduler and a manual fire share this
 * path so both race the merchant on the same version.
 */
public final class ExpireIncomingCreditService implements ExpireIncomingCreditUseCase {
    private final ReturnFlow flow;

    public ExpireIncomingCreditService(ReturnFlow flow) {
        this.flow = flow;
    }

    @Override
    public DecisionResult expire(ExpireIncomingCreditCommand command) {
        return flow.expire(command.creditId(), command.expectedVersion(), command.now(),
                Commands.caller(new Principal.SystemJob("scheduler")));
    }
}
