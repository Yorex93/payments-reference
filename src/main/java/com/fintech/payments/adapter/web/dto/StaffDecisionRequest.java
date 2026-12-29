package com.fintech.payments.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** {@code actor} is the person deciding. {@code expectedVersion} is the version they were shown. */
public record StaffDecisionRequest(@NotNull Long expectedVersion, @NotBlank String actor, @NotBlank String reason) {
}
