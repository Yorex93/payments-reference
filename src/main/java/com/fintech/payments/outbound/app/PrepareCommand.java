package com.fintech.payments.outbound.app;

import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

/**
 * Input to a side-effect-free quote. The stamp is the config the caller reviewed;
 * confirm copies it onto the transfer so a later dispute can see which routing bundle
 * was in force, rather than re-reading "current" config.
 */
public record PrepareCommand(
        Market market,
        String callerId,
        Money amount,
        Destination destination,
        String channel,
        ConfigStamp stamp
) {
    public PrepareCommand {
        Limits.require(callerId, "caller", Limits.IDENTIFIER);
        Limits.require(channel, "channel", Limits.CHANNEL);
    }
}
