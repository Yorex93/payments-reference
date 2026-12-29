package com.fintech.payments.roles;

import com.fintech.payments.inbound.app.port.ReceiveIncomingCreditUseCase;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.outbound.app.ProviderCallbackCommand;
import com.fintech.payments.outbound.app.port.HandleProviderCallbackUseCase;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.List;

/**
 * {@code payments-callbacks}: provider messages in. Outbound callbacks go through
 * {@link HandleProviderCallbackUseCase}. Inbound messages are normalised by the adapter
 * for that provider before {@link ReceiveIncomingCreditUseCase} applies the ingress dedupe.
 */
public final class PaymentsCallbacks {
    private final HandleProviderCallbackUseCase outboundCallbacks;
    private final ReceiveIncomingCreditUseCase receiveCredit;
    private final List<InboundProviderPort> inboundProviders;

    public PaymentsCallbacks(
            HandleProviderCallbackUseCase outboundCallbacks,
            ReceiveIncomingCreditUseCase receiveCredit,
            List<InboundProviderPort> inboundProviders
    ) {
        this.outboundCallbacks = outboundCallbacks;
        this.receiveCredit = receiveCredit;
        this.inboundProviders = List.copyOf(inboundProviders);
    }

    public Transfer onOutboundCallback(String providerCode, String providerReference, ProviderOutcome outcome) {
        return outboundCallbacks.handle(new ProviderCallbackCommand(providerCode, providerReference, outcome));
    }

    public IncomingCredit onInbound(RawInboundMessage message) {
        var adapter = inboundProviders.stream()
                .filter(provider -> provider.providerCode().equals(message.provider()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("unknown inbound provider " + message.provider()));
        return receiveCredit.receive(adapter.normalize(message));
    }
}
