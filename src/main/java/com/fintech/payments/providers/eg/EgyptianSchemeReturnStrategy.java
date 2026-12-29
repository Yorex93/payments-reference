package com.fintech.payments.providers.eg;

import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.ArrayList;
import java.util.List;

/**
 * Egypt return. Sends a scheme return message ({@code DEMO-EG-SCHEME-RETURN}) and does
 * not open an outbound transfer. {@code returnTransferId} stays null so the credit return
 * cannot be confused with Nigeria's payout. The demo answers {@code SUCCEEDED}; a real
 * scheme could answer {@code UNKNOWN}, which the inbound service would leave pending.
 */
public final class EgyptianSchemeReturnStrategy implements ReturnStrategy {
    public static final String MECHANISM = "SCHEME_RETURN";
    public static final String DEMO_MESSAGE = "DEMO-EG-SCHEME-RETURN";
    private final List<ReturnInstruction> sent = new ArrayList<>();

    @Override
    public Market market() {
        return Market.EG;
    }

    @Override
    public ReturnResult execute(ReturnInstruction instruction) {
        if (instruction.market() != Market.EG) {
            throw new IllegalArgumentException("Egyptian scheme return is configured for EG");
        }
        sent.add(instruction);
        return new ReturnResult(
                MECHANISM,
                null,
                DEMO_MESSAGE,
                new ProviderOutcome.Succeeded("demo-eg-scheme-" + instruction.creditId())
        );
    }

    public List<ReturnInstruction> sent() {
        return List.copyOf(sent);
    }
}
