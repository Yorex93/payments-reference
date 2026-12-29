package com.fintech.payments.adapter.web.dto;

import java.util.List;

/**
 * Keyset page of customer payments. {@code nextCursor} is opaque.
 */
public record CustomerPaymentPageResponse(
        List<CustomerPaymentItemResponse> items,
        String nextCursor,
        boolean hasMore
) {
}
