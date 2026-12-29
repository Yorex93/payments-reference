package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.AcceptIncomingCreditUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

/**
 * Plain-Java merchant-accept use case. Settlement uses {@code settle:{id}} only after
 * this caller wins the optimistic lock.
 */
public final class AcceptIncomingCreditService implements AcceptIncomingCreditUseCase {
    private final IncomingCreditFlow flow;

    public AcceptIncomingCreditService(IncomingCreditFlow flow) {
        this.flow = flow;
    }

    @Override
    public DecisionResult accept(AcceptIncomingCreditCommand command) {
        return flow.accept(command.creditId(), command.expectedVersion(), command.actor(),
                Commands.caller(new Principal.Merchant(command.actor())));
    }
}
