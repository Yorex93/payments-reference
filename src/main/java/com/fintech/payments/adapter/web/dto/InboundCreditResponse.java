package com.fintech.payments.adapter.web.dto;

/**
 * Web response for an inbound credit.
 */
public record InboundCreditResponse(
        String creditId,
        String state,
        long version
) {
}
