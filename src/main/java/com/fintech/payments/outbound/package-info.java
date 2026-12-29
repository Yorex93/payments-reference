/**
 * Outbound bounded context: a caller asks us to move money to a destination.
 *
 * <p>The aggregates are {@code PaymentIntent} (a quote that can expire before it becomes money)
 * and {@code Transfer} (the money movement, with {@code Attempt} inside it).
 * This context reserves, captures, and releases a core-banking hold. It does not credit a
 * beneficiary, resolve a virtual account, or know how Nigeria, Kenya, Egypt, or South Africa
 * format a scheme message. Those are inbound and adapter responsibilities.
 *
 * <p>{@code domain} holds the invariants. {@code app} orchestrates ports. {@code store} is the
 * repository boundary, including the optimistic version check. Nothing here may depend on
 * {@code inbound} or on a market adapter class.
 */
package com.fintech.payments.outbound;
