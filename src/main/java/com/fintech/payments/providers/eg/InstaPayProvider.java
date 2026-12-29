package com.fintech.payments.providers.eg;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * Egypt instant push. Submit returns {@code SUCCEEDED} or {@code UNKNOWN}. Unknown is
 * the same fence as everywhere else: no failover, hold stays, status query may resolve it.
 */
public final class InstaPayProvider extends ScriptedOutboundProvider {
    public static final String CODE = "demo-eg-instapay";

    public InstaPayProvider() {
        super(CODE, Market.EG);
    }
}
