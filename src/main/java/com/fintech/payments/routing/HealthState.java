package com.fintech.payments.routing;

/**
 * Coarse health used by the engine. {@link #DOWN} is the only state removed from
 * eligibility. {@link #DEGRADED} still routes, and loses on {@code HEALTH_WEIGHTED}
 * ordering. {@link #INSUFFICIENT_DATA} is treated as routable so a new provider is not
 * stuck until the window fills.
 */
public enum HealthState {
    HEALTHY,
    DEGRADED,
    DOWN,
    INSUFFICIENT_DATA
}
