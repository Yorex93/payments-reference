/**
 * Routing bounded context: choose one provider for a market, institution, and amount.
 *
 * <p>The engine does not submit payments and does not know scheme payloads. It applies
 * eligibility (kill switch, liquidity, amount band, health) and then exactly one rule level,
 * in the order institution, then institution group, then default. Health is a sliding window
 * with two fault classes so a destination that rejects payments does not mark the provider
 * itself down. Thresholds in this package are demo fixtures, not regulatory limits.
 *
 * <p>Routing must not depend on outbound, inbound, ports, or market adapters. Callers pass a
 * {@code RoutingPolicy} in and receive a {@code RoutingDecision} out.
 */
package com.fintech.payments.routing;
