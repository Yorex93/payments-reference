package com.fintech.payments.adapter.web.dto;

import java.time.Instant;

public record TransferAttentionResponse(String transferId, String attemptId, String providerCode, String reason, Instant since) {
}
