package com.fintech.payments.providers.ng;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * Nigeria instant account-transfer provider that answers inside {@code submit}.
 * A synchronous success or a definite failure is why this market can failover on the
 * same confirm when {@code moneyMoved} is false. The provider code is supplied by the
 * composition root so two routes (primary and fallback) can be two instances.
 */
public final class SyncNipProvider extends ScriptedOutboundProvider {
    public SyncNipProvider(String providerCode) {
        super(providerCode, Market.NG);
    }
}
