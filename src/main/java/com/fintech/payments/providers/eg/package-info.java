/**
 * Egypt ({@code EG}) adapters.
 *
 * <p>Outbound is an instant push, which answers succeeded or unknown, and an ACH-style batch,
 * which answers accepted and later settles. Inbound accepts the same two methods, but only
 * when the payer address is an Egyptian IBAN or payment address. A return is a scheme
 * message ({@code DEMO-EG-SCHEME-RETURN}), not a new outbound transfer. This package does
 * not import the other market adapters.
 */
package com.fintech.payments.providers.eg;
