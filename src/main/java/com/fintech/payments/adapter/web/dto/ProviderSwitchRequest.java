package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.shared.Limits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Who stops or starts a provider, and why. */
public record ProviderSwitchRequest(
        @NotBlank @Size(max = Limits.IDENTIFIER) String actor,
        @NotBlank @Size(max = Limits.REASON) String reason
) {
}
