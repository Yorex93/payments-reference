package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Provider webhook for an outbound attempt.
 */
public record OutboundCallbackRequest(
        @NotBlank String providerCode,
        @NotBlank String providerReference,
        @NotBlank String outcome,
        String providerRef,
        Boolean moneyMoved,
        String reason
) {
}
