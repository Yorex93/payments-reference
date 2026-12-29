package com.fintech.payments.providers.ng;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * Nigeria instant provider that may accept or time out. A timeout is scripted as
 * {@code UNKNOWN}, which is the case that must not failover and must not release the
 * hold. Resolution waits for a callback or a status query.
 */
public final class AsyncNipProvider extends ScriptedOutboundProvider {
    public AsyncNipProvider(String providerCode) {
        super(providerCode, Market.NG);
    }
}
