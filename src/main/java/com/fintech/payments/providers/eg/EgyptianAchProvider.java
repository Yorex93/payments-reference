package com.fintech.payments.providers.eg;

import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.shared.Market;

/**
 * Egypt batch credit. Submit returns {@code ACCEPTED}; a later settlement callback moves
 * the attempt to succeeded or failed. The batch shape is why this provider exists beside
 * the instant one, not a branch inside {@code Transfer}.
 */
public final class EgyptianAchProvider extends ScriptedOutboundProvider {
    public static final String CODE = "demo-eg-ach";

    public EgyptianAchProvider() {
        super(CODE, Market.EG);
    }
}
