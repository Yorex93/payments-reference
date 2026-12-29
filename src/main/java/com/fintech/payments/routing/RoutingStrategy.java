package com.fintech.payments.routing;

/**
 * How eligible providers are ordered after rules have filtered them.
 * {@link #PRIORITY} is lowest priority number first. {@link #LOWEST_COST} uses the demo
 * cost, then priority. {@link #HEALTH_WEIGHTED} prefers the higher health score, then priority.
 */
public enum RoutingStrategy {
    PRIORITY,
    HEALTH_WEIGHTED,
    LOWEST_COST
}
