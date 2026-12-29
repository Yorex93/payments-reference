package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.shared.Limits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** {@code reason} is the one from the list that staff looked at. {@code paid} has no default: guessing it could pay twice. */
public record ResolveAttemptRequest(
        @NotBlank String reason,
        @NotBlank String actor,
        @NotNull Boolean paid,
        @NotBlank @Size(max = Limits.IDENTIFIER) String evidence
) {
}
