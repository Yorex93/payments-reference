package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.RequestIncomingCreditReturnUseCase;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

/**
 * Plain-Java return-request use case for a credit that is already spendable.
 */
public final class RequestIncomingCreditReturnService implements RequestIncomingCreditReturnUseCase {
    private final ReturnFlow flow;

    public RequestIncomingCreditReturnService(ReturnFlow flow) {
        this.flow = flow;
    }

    @Override
    public DecisionResult requestReturn(RequestIncomingCreditReturnCommand command) {
        return flow.requestReturn(command.creditId(), command.expectedVersion(), command.reason(),
                Commands.caller(command.actor() == null ? Principal.Staff.UNIDENTIFIED : new Principal.Staff(command.actor())));
    }
}
