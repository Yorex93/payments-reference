package com.fintech.payments.roles;

import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.providers.spi.ReturnStrategyCatalog;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.Deadline;
import com.fintech.payments.runtime.ProviderTimeoutException;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Catalog backed by a map the composition root fills. Every market needs an entry, or its
 * held credits could never go back. A scheme
 * that does not answer in time leaves the return unknown, so staff look it up. A return is refused
 * inside a command, because a command may be retried.
 */
public final class MapReturnStrategies implements ReturnStrategyCatalog {
    private final Map<Market, ReturnStrategy> strategies;

    public MapReturnStrategies(Map<Market, ReturnStrategy> strategies, Duration timeout) {
        if (!strategies.keySet().containsAll(EnumSet.allOf(Market.class))) {
            throw new IllegalArgumentException("every market needs a return strategy, found " + strategies.keySet());
        }
        this.strategies = strategies.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                entry -> new Guarded(entry.getValue(), timeout)));
    }

    @Override
    public ReturnStrategy forMarket(Market market) {
        return strategies.get(market);
    }

    private record Guarded(ReturnStrategy strategy, Duration timeout) implements ReturnStrategy {
        @Override
        public Market market() {
            return strategy.market();
        }

        @Override
        public boolean repeatable() {
            return strategy.repeatable();
        }

        @Override
        public ReturnResult execute(ReturnInstruction instruction) {
            Commands.requireNoneRunning("a return");
            if (repeatable()) {
                return strategy.execute(instruction); // a transfer, whose own provider calls are bounded already
            }
            try {
                return Deadline.within(timeout, "the " + market() + " return scheme", () -> strategy.execute(instruction));
            } catch (ProviderTimeoutException late) {
                return new ReturnResult(null, null, null, new ProviderOutcome.Unknown("RETURN_TIMEOUT"));
            }
        }

        @Override
        public Optional<ReturnResult> progress(UUID returnTransferId) {
            return strategy.progress(returnTransferId);
        }
    }
}
