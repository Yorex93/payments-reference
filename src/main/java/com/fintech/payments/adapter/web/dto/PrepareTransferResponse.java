package com.fintech.payments.adapter.web.dto;

/**
 * Web response for a prepared intent. The domain aggregate is not serialised directly.
 */
public record PrepareTransferResponse(
        String intentId,
        String state,
        boolean routeAvailable,
        String expiresAt
) {
}
