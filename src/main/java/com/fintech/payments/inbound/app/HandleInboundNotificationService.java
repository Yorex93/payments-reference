package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.port.HandleInboundNotificationUseCase;
import com.fintech.payments.inbound.app.port.ReceiveIncomingCreditUseCase;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.RefusedRequestException;

import java.util.List;

/**
 * Plain-Java inbound webhook use case. The market adapter normalises; receive applies
 * the ingress dedupe.
 */
public final class HandleInboundNotificationService implements HandleInboundNotificationUseCase {
    private final ReceiveIncomingCreditUseCase receiveCredit;
    private final List<InboundProviderPort> inboundProviders;

    public HandleInboundNotificationService(
            ReceiveIncomingCreditUseCase receiveCredit,
            List<InboundProviderPort> inboundProviders
    ) {
        this.receiveCredit = receiveCredit;
        this.inboundProviders = List.copyOf(inboundProviders);
    }

    @Override
    public IncomingCredit handle(RawInboundMessage message) {
        var adapter = inboundProviders.stream()
                .filter(provider -> provider.providerCode().equals(message.provider()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("unknown inbound provider " + message.provider()));
        return receiveCredit.receive(normalized(adapter, message));
    }

    private static ReceiveCommand normalized(InboundProviderPort adapter, RawInboundMessage message) {
        try {
            return adapter.normalize(message);
        } catch (IllegalArgumentException unreadable) {
            throw new RefusedRequestException(unreadable.getMessage(), unreadable);
        }
    }
}
