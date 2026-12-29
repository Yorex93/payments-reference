package com.fintech.payments.adapter.web.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Web request for confirm / initiate.
 */
public record ConfirmTransferRequest(
        @NotNull UUID intentId,
        @NotBlank String callerId,
        @NotBlank String idempotencyKey,
        @NotBlank String sourceAccountId,
        @NotBlank String market,
        String profile
) {
}
