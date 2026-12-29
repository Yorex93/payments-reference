package com.fintech.payments.adapter.web.dto;

/** {@code applied} is false when nothing was changed, and {@code reason} says why. */
public record TransferDecisionResponse(String transferId, String state, long version, boolean applied, String reason) {
}
