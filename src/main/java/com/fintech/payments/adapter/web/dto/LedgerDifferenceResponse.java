package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.ports.LedgerDifferences;

import java.time.Instant;

/** A payment that does not agree with the ledger. */
public record LedgerDifferenceResponse(String paymentId, String kind, String what, Instant since) {
    public static LedgerDifferenceResponse from(LedgerDifferences.Difference difference) {
        return new LedgerDifferenceResponse(
                difference.paymentId().toString(), difference.kind().name(), difference.what(), difference.since());
    }
}
