package com.fintech.payments.ports;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.util.UUID;

/**
 * Sanctions and fraud advice. Outbound and inbound both call it, and both treat
 * {@code BLOCK} and {@code CHALLENGE} as "do not complete", but the concrete consequence
 * differs: outbound rejects before a hold, inbound either reviews or starts a return.
 */
public interface ScreeningPort {
    ScreeningAdvice screenOutbound(UUID transferId, Money amount, Market market);

    ScreeningAdvice screenInbound(UUID creditId, Money amount, Market market);
}
