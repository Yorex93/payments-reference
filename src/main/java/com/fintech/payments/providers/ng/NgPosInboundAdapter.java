package com.fintech.payments.providers.ng;

import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.providers.support.InboundMessages;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;

/**
 * Nigeria POS virtual-account notifications. The adapter's only job is to refuse a
 * message that is not this provider, this market, or a Nigerian bank-account payer.
 * Escrow versus immediate credit is not decided here; the directory policy on the
 * destination account does that, so a non-POS Nigerian credit can share the same
 * inbound aggregate.
 */
public final class NgPosInboundAdapter implements InboundProviderPort {
    public static final String CODE = "demo-ng-pos";
    public static final String METHOD = "NG_POS_VIRTUAL_ACCOUNT";

    @Override
    public String providerCode() {
        return CODE;
    }

    @Override
    public Market market() {
        return Market.NG;
    }

    @Override
    public ReceiveCommand normalize(RawInboundMessage message) {
        if (!CODE.equals(message.provider()) || message.market() != Market.NG || !METHOD.equals(message.method())) {
            throw new IllegalArgumentException("not an NG POS virtual-account notification");
        }
        if (!(message.payer() instanceof Destination.NigerianBankAccount)) {
            throw new IllegalArgumentException("POS payer must be a Nigerian bank account");
        }
        return InboundMessages.toCommand(message);
    }
}
