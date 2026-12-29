package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.shared.Limits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Why a payment and the ledger differ. {@code what} is the text that staff read, as the list gave it. */
public record ExplainedDifferenceRequest(
        @NotBlank @Size(max = Limits.REASON) String what,
        @NotBlank @Size(max = Limits.IDENTIFIER) String actor,
        @NotBlank @Size(max = Limits.REASON) String note
) {
}
