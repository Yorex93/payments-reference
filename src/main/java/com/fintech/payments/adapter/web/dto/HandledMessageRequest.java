package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.shared.Limits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Who dealt with something that waited for a person, and how. */
public record HandledMessageRequest(
        @NotBlank @Size(max = Limits.IDENTIFIER) String actor,
        @NotBlank @Size(max = Limits.REASON) String note
) {
}
