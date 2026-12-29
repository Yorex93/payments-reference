/**
 * Test and demo support behind the provider ports.
 *
 * <p>These types are not a market. They script {@code ProviderOutcome}s and map an already
 * normalised inbound message onto a {@code ReceiveCommand}, so scenarios can force failover,
 * unknown, and duplicate ingress without standing up a scheme. Market adapters extend or call
 * them. The outbound and inbound cores must not depend on this package; ArchUnit treats it
 * as an adapter implementation.
 */
package com.fintech.payments.providers.support;
