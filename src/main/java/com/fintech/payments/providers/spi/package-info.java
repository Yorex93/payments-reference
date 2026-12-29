/**
 * Ports the payments contexts use to reach a scheme without naming a market implementation.
 *
 * <p>Outbound submits and status-queries. Inbound normalises a raw notification into a
 * {@code ReceiveCommand}. Returns go through {@code ReturnStrategy}, selected by market from
 * a catalog, so Nigeria can pay the original payer with a new transfer while Egypt and
 * South Africa emit a scheme return message. The core never imports {@code providers.ng},
 * {@code providers.ke}, {@code providers.eg}, or {@code providers.za}.
 */
package com.fintech.payments.providers.spi;
