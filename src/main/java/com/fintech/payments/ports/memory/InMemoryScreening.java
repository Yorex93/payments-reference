package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;

import java.util.UUID;

/**
 * Screening double. Tests flip the advice to prove outbound rejects before a hold and
 * inbound either reviews or returns, without embedding those cases in the aggregate.
 */
public class InMemoryScreening implements ScreeningPort {
    private ScreeningAdvice outbound = ScreeningAdvice.ALLOW;
    private ScreeningAdvice inbound = ScreeningAdvice.ALLOW;
    private int inboundCalls;
    private int outboundCalls;

    public void setOutbound(ScreeningAdvice advice) {
        this.outbound = advice;
    }

    public void setInbound(ScreeningAdvice advice) {
        this.inbound = advice;
    }

    public int inboundCalls() {
        return inboundCalls;
    }

    public int outboundCalls() {
        return outboundCalls;
    }

    @Override
    public ScreeningAdvice screenOutbound(UUID transferId, Money amount, Market market) {
        outboundCalls++;
        return outbound;
    }

    @Override
    public ScreeningAdvice screenInbound(UUID creditId, Money amount, Market market) {
        inboundCalls++;
        return inbound;
    }
}
