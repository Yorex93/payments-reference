package com.fintech.payments.providers.ke;

import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.providers.support.InboundMessages;
import com.fintech.payments.shared.Market;

import java.util.Set;

/**
 * Kenya inbound mobile money: a customer-to-business confirmation and an STK push.
 * Both become the same {@code ReceiveCommand}. The adapter checks provider, market, and
 * method, and leaves wallet-versus-paybill-versus-till to the sealed destination the
 * caller already built.
 */
public final class MpesaInboundAdapter implements InboundProviderPort {
    public static final String CODE = "demo-ke-mpesa";
    public static final String C2B = "KE_MPESA_C2B";
    public static final String STK = "KE_MPESA_STK";
    private static final Set<String> METHODS = Set.of(C2B, STK);

    @Override
    public String providerCode() {
        return CODE;
    }

    @Override
    public Market market() {
        return Market.KE;
    }

    @Override
    public ReceiveCommand normalize(RawInboundMessage message) {
        if (!CODE.equals(message.provider()) || message.market() != Market.KE || !METHODS.contains(message.method())) {
            throw new IllegalArgumentException("not a KE mobile-money inbound notification");
        }
        return InboundMessages.toCommand(message);
    }
}
