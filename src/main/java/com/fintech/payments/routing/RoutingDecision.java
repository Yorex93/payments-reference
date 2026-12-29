package com.fintech.payments.routing;

import java.util.List;
import java.util.UUID;

/**
 * The provider chosen for one send, plus the level that won and the full ranking.
 * Stored with the attempt-started event so a later failover or dispute can see why this provider was
 * first, without re-running the engine against config that may have changed.
 * {@code id} is a UUIDv4, same non-monotonic choice as the aggregate keys.
 */
public record RoutingDecision(
        UUID id,
        String providerCode,
        RoutingStrategy strategy,
        RuleLevel matchedLevel,
        int policyVersion,
        List<String> rankedProviders
) {
    public RoutingDecision {
        if (id == null || providerCode == null || providerCode.isBlank() || strategy == null || matchedLevel == null) {
            throw new IllegalArgumentException("routing decision is incomplete");
        }
        rankedProviders = List.copyOf(rankedProviders);
        if (rankedProviders.isEmpty()) {
            throw new IllegalArgumentException("ranked providers are required");
        }
    }
}
