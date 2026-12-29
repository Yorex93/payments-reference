package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * Web request for prepare. Distinct from {@code PrepareCommand}: this type carries
 * strings the HTTP client sent, and the controller maps them onto the domain command.
 */
public record PrepareTransferRequest(
        @NotBlank String market,
        @NotBlank String callerId,
        @Positive long amountMinor,
        @NotBlank String currency,
        @NotBlank String destinationType,
        @NotBlank String institutionId,
        @NotBlank String identifier,
        String identifierDetail,
        String channel
) {
}
