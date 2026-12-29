package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.ReceiveIncomingCreditUseCase;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;

/**
 * Plain-Java inbound receive use case. Ingress dedupe and escrow stay in the inbound
 * operations; this type is the driving-port implementation controllers call.
 */
public final class ReceiveIncomingCreditService implements ReceiveIncomingCreditUseCase {
    private final IncomingCreditFlow flow;

    public ReceiveIncomingCreditService(IncomingCreditFlow flow) {
        this.flow = flow;
    }

    @Override
    public IncomingCredit receive(ReceiveCommand command) {
        return flow.receive(command, Commands.caller(new Principal.Provider(command.provider())));
    }
}
