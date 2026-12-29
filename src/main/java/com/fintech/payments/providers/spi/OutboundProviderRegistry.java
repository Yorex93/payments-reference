package com.fintech.payments.providers.spi;

/**
 * Looks up an outbound adapter by the provider code routing chose. The registry is how
 * the service stays free of market types: it has a code, not a class.
 */
public interface OutboundProviderRegistry {
    OutboundProviderPort require(String providerCode);
}
