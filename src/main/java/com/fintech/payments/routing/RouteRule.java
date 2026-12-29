package com.fintech.payments.routing;

/**
 * One override inside a single {@link RuleLevel}. {@code target} is an institution id for
 * {@code INSTITUTION}, a group name for {@code GROUP}, and the policy's default group for
 * {@code DEFAULT}. Modes do not cascade across levels; see {@code RoutingEngine}.
 */
public record RouteRule(RuleLevel level, String target, RuleMode mode, String providerCode) {
    public RouteRule {
        if (level == null || mode == null) {
            throw new IllegalArgumentException("rule level and mode are required");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("rule target is required");
        }
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("providerCode is required");
        }
    }
}
