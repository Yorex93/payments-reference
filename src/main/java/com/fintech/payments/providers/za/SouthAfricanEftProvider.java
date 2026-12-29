package com.fintech.payments.providers.za;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * South Africa batch EFT. Submit accepts, and a later callback settles, mirroring the
 * Egypt batch provider so the core has one {@code ACCEPTED} path for every market.
 */
public final class SouthAfricanEftProvider extends ScriptedOutboundProvider {
    public static final String CODE = "demo-za-eft";

    public SouthAfricanEftProvider() {
        super(CODE, Market.ZA);
    }
}
