package com.fintech.payments.providers.support;

import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.OutboundProviderRegistry;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Registry built from the providers the composition root registered. Duplicate provider
 * codes fail at construction, which is preferable to routing a payment at an ambiguous adapter.
 */
public final class FixedProviderRegistry implements OutboundProviderRegistry {
    private final Map<String, OutboundProviderPort> providers;

    public FixedProviderRegistry(List<OutboundProviderPort> providers) {
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(OutboundProviderPort::providerCode, Function.identity()));
    }

    @Override
    public OutboundProviderPort require(String providerCode) {
        var provider = providers.get(providerCode);
        if (provider == null) {
            throw new IllegalArgumentException("unknown provider " + providerCode);
        }
        return provider;
    }
}
