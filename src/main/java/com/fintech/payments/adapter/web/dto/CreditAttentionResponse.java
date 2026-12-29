package com.fintech.payments.adapter.web.dto;

import java.time.Instant;

public record CreditAttentionResponse(String creditId, long version, String reason, Instant since, boolean overdue) {
}
