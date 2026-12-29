package com.fintech.payments.providers.za;

import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.ArrayList;
import java.util.List;

/**
 * South Africa return. A scheme message ({@code DEMO-ZA-SCHEME-RETURN}), not a new
 * outbound transfer. Same split as Egypt: the mechanism is data on the credit return,
 * and the aggregate does not know the scheme.
 */
public final class SouthAfricanSchemeReturnStrategy implements ReturnStrategy {
    public static final String MECHANISM = "SCHEME_RETURN";
    public static final String DEMO_MESSAGE = "DEMO-ZA-SCHEME-RETURN";
    private final List<ReturnInstruction> sent = new ArrayList<>();

    @Override
    public Market market() {
        return Market.ZA;
    }

    @Override
    public ReturnResult execute(ReturnInstruction instruction) {
        if (instruction.market() != Market.ZA) {
            throw new IllegalArgumentException("South African scheme return is configured for ZA");
        }
        sent.add(instruction);
        return new ReturnResult(
                MECHANISM,
                null,
                DEMO_MESSAGE,
                new ProviderOutcome.Succeeded("demo-za-scheme-" + instruction.creditId())
        );
    }

    public List<ReturnInstruction> sent() {
        return List.copyOf(sent);
    }
}
