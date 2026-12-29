package com.fintech.payments.runtime;

import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.OutboundProviderRegistry;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.time.Duration;

/**
 * Registry decorator that puts every submit and status query through the provider's
 * own bulkhead. The outbound service still sees {@link OutboundProviderRegistry}; it
 * does not know which schemes are slow. No call lasts longer than {@code limit}, waiting for a
 * slot included. Calls from inside a command are refused, because a
 * command may be retried.
 */
public final class BulkheadedProviderRegistry implements OutboundProviderRegistry {
    private final OutboundProviderRegistry delegate;
    private final ProviderBulkhead bulkhead;
    private final Duration limit;
    private final OutsideCalls calls;

    public BulkheadedProviderRegistry(OutboundProviderRegistry delegate, ProviderBulkhead bulkhead, Duration limit, OutsideCalls calls) {
        this.calls = calls;
        this.limit = limit;
        this.delegate = delegate;
        this.bulkhead = bulkhead;
    }

    @Override
    public OutboundProviderPort require(String providerCode) {
        return new BulkheadedPort(delegate.require(providerCode), bulkhead, limit, calls);
    }

    private record BulkheadedPort(OutboundProviderPort delegate, ProviderBulkhead bulkhead, Duration limit,
                                  OutsideCalls calls) implements OutboundProviderPort {
        @Override
        public String providerCode() {
            return delegate.providerCode();
        }

        @Override
        public Market market() {
            return delegate.market();
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            Commands.requireNoneRunning("a provider");
            return calls.watch(providerCode(), "submit", () -> Deadline.within(limit, providerCode(),
                    () -> bulkhead.call(providerCode(), () -> delegate.submit(request))));
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            Commands.requireNoneRunning("a provider");
            return calls.watch(providerCode(), "status", () -> Deadline.within(limit, providerCode(),
                    () -> bulkhead.query(providerCode(), () -> delegate.statusQuery(query))));
        }
    }
}
