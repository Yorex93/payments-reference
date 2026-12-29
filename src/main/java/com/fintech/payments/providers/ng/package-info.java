/**
 * Nigeria ({@code NG}) adapters.
 *
 * <p>Outbound is shown as a synchronous instant account transfer and an asynchronous one that
 * can time out into {@code UNKNOWN}. Inbound is a POS virtual-account notification: the
 * merchant must accept before escrow is settled, which is an inbound policy, not a branch
 * inside {@code Transfer}. A rejected or timed-out credit is returned by opening a new
 * outbound {@code Transfer} with {@code profile = RETURN}. This package does not import the
 * Kenya, Egypt, or South Africa adapters.
 */
package com.fintech.payments.providers.ng;
