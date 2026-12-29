/**
 * Kenya ({@code KE}) adapters.
 *
 * <p>Outbound is an asynchronous mobile-money payout: the provider accepts, and a later
 * callback or status query resolves the attempt. Inbound covers a customer-to-business
 * confirmation and an STK push, both normalised to the same {@code ReceiveCommand}. A return
 * is a new payout to the payer, like in Nigeria. This package does not import the other market adapters.
 */
package com.fintech.payments.providers.ke;
