package com.fintech.payments.adapter.web.dto;

/**
 * Result of a merchant decision. {@code applied} is false when the caller lost the race.
 */
public record CreditDecisionResponse(
        String creditId,
        String state,
        long version,
        boolean applied,
        String reason
) {
}
