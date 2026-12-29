/**
 * Inbound application service: ingress, screening, escrow, acceptance, and returns.
 *
 * <p>Duplicate scheme notifications collapse here, before a second aggregate is created.
 * Merchant decisions take the version the caller observed; a lost race returns
 * {@code Unchanged} and does not post a second settlement or a second return.
 */
package com.fintech.payments.inbound.app;
