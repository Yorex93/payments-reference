package com.fintech.payments.routing;

import com.fintech.payments.shared.Market;

import java.util.List;

/**
 * Immutable routing configuration for one market. {@code version} is stamped onto each
 * {@link RoutingDecision} so the attempt-started event records which policy produced it.
 * {@code failoverEnabled} is consulted by the outbound service, not by the engine: the
 * engine only ranks, and the service decides whether a definite failure may call
 * {@code choose} again. {@code liquidityFloor} drops candidates that cannot cover the
 * payment's working balance in this demo.
 */
public record RoutingPolicy(
        Market market,
        int version,
        boolean failoverEnabled,
        RoutingStrategy strategy,
        long liquidityFloor,
        String defaultGroup,
        List<ProviderCandidate> candidates,
        List<RouteRule> rules
) {
    public RoutingPolicy {
        if (market == null || strategy == null) {
            throw new IllegalArgumentException("market and strategy are required");
        }
        if (version < 1) {
            throw new IllegalArgumentException("policy version must be >= 1");
        }
        if (defaultGroup == null || defaultGroup.isBlank()) {
            throw new IllegalArgumentException("defaultGroup is required");
        }
        candidates = List.copyOf(candidates);
        rules = List.copyOf(rules);
    }
}
