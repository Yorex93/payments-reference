package com.fintech.payments.providers.eg;

import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.providers.support.InboundMessages;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;

import java.util.Set;

/**
 * Egypt inbound instant push and batch file items. Payers must be an Egyptian IBAN or
 * payment address. Anything else is rejected at the edge so the aggregate never sees a
 * destination from another market.
 */
public final class EgyptianInboundAdapter implements InboundProviderPort {
    public static final String CODE = "demo-eg-inbound";
    public static final String INSTANT = "EG_INSTAPAY";
    public static final String ACH = "EG_ACH_BATCH";
    private static final Set<String> METHODS = Set.of(INSTANT, ACH);

    @Override
    public String providerCode() {
        return CODE;
    }

    @Override
    public Market market() {
        return Market.EG;
    }

    @Override
    public ReceiveCommand normalize(RawInboundMessage message) {
        if (!CODE.equals(message.provider()) || message.market() != Market.EG || !METHODS.contains(message.method())) {
            throw new IllegalArgumentException("not an EG inbound notification");
        }
        if (!(message.payer() instanceof Destination.EgyptianIban) && !(message.payer() instanceof Destination.EgyptianIpa)) {
            throw new IllegalArgumentException("EG payer must be an IBAN or payment address");
        }
        return InboundMessages.toCommand(message);
    }
}
