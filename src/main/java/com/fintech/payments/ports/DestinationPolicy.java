package com.fintech.payments.ports;

/**
 * How an inbound destination wants to be credited, resolved from the virtual-account
 * directory rather than hard-coded per market. {@code MERCHANT_ACCEPTANCE} is what sends
 * a POS virtual account through escrow. {@code settlementAccountRef} is where
 * {@code settle:{id}} lands after the merchant accepts.
 */
public record DestinationPolicy(
        String product,
        String ownerRef,
        AcceptanceRequirement acceptance,
        String settlementAccountRef
) {
    public DestinationPolicy {
        if (product == null || product.isBlank()) {
            throw new IllegalArgumentException("product is required");
        }
        if (ownerRef == null || ownerRef.isBlank()) {
            throw new IllegalArgumentException("ownerRef is required");
        }
        if (acceptance == null) {
            throw new IllegalArgumentException("acceptance is required");
        }
        if (settlementAccountRef == null || settlementAccountRef.isBlank()) {
            throw new IllegalArgumentException("settlementAccountRef is required");
        }
    }
}
