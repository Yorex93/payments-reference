package com.fintech.payments.providers.ke;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * Kenya business-to-customer payout. The realistic answer is {@code Accepted}: the
 * attempt stays open and {@code PENDING} until a callback. There is no synchronous
 * success path in the Kenya scenarios, so failover is not what this adapter demonstrates.
 */
public final class MpesaB2cProvider extends ScriptedOutboundProvider {
    public static final String CODE = "demo-ke-mpesa-b2c";

    public MpesaB2cProvider() {
        super(CODE, Market.KE);
    }
}
