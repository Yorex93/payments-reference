package com.fintech.payments.providers.spi;

/**
 * Status lookup. {@code providerReference} is ours; {@code providerRef} is the scheme's,
 * and may be null while the outcome is still unknown.
 */
public record ProviderStatusQuery(String providerReference, String providerRef) {
}
