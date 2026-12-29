/**
 * Shared kernel: money, the four markets, address shapes, provider outcomes, and identifiers.
 *
 * <p>This package owns vocabulary every context must agree on, and nothing that is a use case.
 * It has no dependency on outbound, inbound, routing, adapters, ports, or roles, so a market
 * rule cannot leak back in as an {@code if (market == ...)} branch. {@code Market} only names
 * a fixture and its currency. The shape of an address is a sealed {@code Destination}. What a
 * scheme does with a failure or a return is a {@code ProviderOutcome} plus a {@code ReturnStrategy}
 * in the adapter that owns that market.
 */
package com.fintech.payments.shared;
