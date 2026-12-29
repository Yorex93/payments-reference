package com.fintech.payments.providers.za;

import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.providers.support.InboundMessages;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;

import java.util.Set;

/**
 * South Africa inbound instant proxy and batch EFT. Payers must be a proxy id or an
 * account number plus branch code. The branch code is part of the address type because
 * an account number alone is not routable in this market.
 */
public final class SouthAfricanInboundAdapter implements InboundProviderPort {
    public static final String CODE = "demo-za-inbound";
    public static final String PAYSHAP = "ZA_PAYSHAP_RTC";
    public static final String EFT = "ZA_EFT_BATCH";
    private static final Set<String> METHODS = Set.of(PAYSHAP, EFT);

    @Override
    public String providerCode() {
        return CODE;
    }

    @Override
    public Market market() {
        return Market.ZA;
    }

    @Override
    public ReceiveCommand normalize(RawInboundMessage message) {
        if (!CODE.equals(message.provider()) || message.market() != Market.ZA || !METHODS.contains(message.method())) {
            throw new IllegalArgumentException("not a ZA inbound notification");
        }
        if (!(message.payer() instanceof Destination.SouthAfricanShapId)
                && !(message.payer() instanceof Destination.SouthAfricanBankAccount)) {
            throw new IllegalArgumentException("ZA payer must be a proxy id or a branch-code account");
        }
        return InboundMessages.toCommand(message);
    }
}
