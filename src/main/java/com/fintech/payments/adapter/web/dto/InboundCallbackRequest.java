package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * Provider webhook for an inbound credit.
 */
public record InboundCallbackRequest(
        @NotBlank String provider,
        @NotBlank String market,
        @NotBlank String method,
        @NotBlank String providerRef,
        @Positive long amountMinor,
        @NotBlank String currency,
        @NotBlank String destinationType,
        @NotBlank String institutionId,
        @NotBlank String payerIdentifier,
        String payerIdentifierDetail,
        @NotBlank String destinationAccountRef
) {
}
