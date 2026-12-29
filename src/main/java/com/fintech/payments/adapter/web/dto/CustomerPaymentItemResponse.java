package com.fintech.payments.adapter.web.dto;

/**
 * One customer-feed row. Status is already the customer-facing value.
 */
public record CustomerPaymentItemResponse(
        String paymentId,
        String leg,
        String source,
        String status,
        long amountMinor,
        String currency,
        String createdAt
) {
}
