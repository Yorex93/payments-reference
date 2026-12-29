package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Merchant accept or reject. {@code actor} says who rejected; accept already names them. {@code expectedVersion} is the optimistic-lock token.
 */
public record MerchantDecisionRequest(
        @NotNull Long expectedVersion,
        @NotBlank String actorOrReason,
        String actor
) {
}
