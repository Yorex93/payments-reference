/**
 * Persistence boundary for inbound credits.
 *
 * <p>Ingress deduplication is enforced by a unique {@code (provider, providerRef)} key,
 * not by a check the caller might skip. Updates use the same optimistic version rule as
 * outbound transfers, which is what makes two POS decisions on one credit safe.
 */
package com.fintech.payments.inbound.store;
