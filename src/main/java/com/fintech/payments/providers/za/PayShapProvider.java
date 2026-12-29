package com.fintech.payments.providers.za;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * South Africa instant proxy or real-time credit. Same {@code ProviderOutcome} contract
 * as the other instant providers; the proxy address type is a {@code Destination}, not a
 * special case in routing.
 */
public final class PayShapProvider extends ScriptedOutboundProvider {
    public static final String CODE = "demo-za-payshap";

    public PayShapProvider() {
        super(CODE, Market.ZA);
    }
}
