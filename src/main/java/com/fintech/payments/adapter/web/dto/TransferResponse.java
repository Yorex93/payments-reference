package com.fintech.payments.adapter.web.dto;

/**
 * Web response for a transfer. Internal {@code UNKNOWN} is mapped to the customer-facing
 * processing label by the controller, so the HTTP body does not leak the operations state.
 */
public record TransferResponse(
        String transferId,
        String state,
        String customerStatus,
        long version,
        int attempts
) {
}
