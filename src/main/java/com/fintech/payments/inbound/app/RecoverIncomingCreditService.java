package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.RecoverIncomingCreditUseCase;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

import java.util.UUID;

/** Plain-Java recovery use case, attributed to the scheduler. */
public final class RecoverIncomingCreditService implements RecoverIncomingCreditUseCase {
    private final IncomingCreditFlow flow;

    public RecoverIncomingCreditService(IncomingCreditFlow flow) {
        this.flow = flow;
    }

    @Override
    public IncomingCredit recover(UUID creditId) {
        return flow.recover(creditId, Commands.caller(new Principal.SystemJob("scheduler")));
    }
}
