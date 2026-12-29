/**
 * Outbound application service. It is the only type in this context allowed to order
 * "reserve, then send, then capture or release".
 *
 * <p>The aggregate decides whether a transition is legal. This package decides which
 * port to call, and it refuses to failover or release a hold when the outcome is
 * {@code UNKNOWN} or when a failure may already have moved money.
 */
package com.fintech.payments.outbound.app;
