package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** {@code paid} has no default: guessing it could pay twice. */
public record ResolveReturnRequest(
        @NotNull Long expectedVersion,
        @NotBlank String actor,
        @NotNull Boolean paid,
        @NotBlank String evidence
) {
}
