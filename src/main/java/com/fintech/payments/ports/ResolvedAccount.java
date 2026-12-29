package com.fintech.payments.ports;

/**
 * Directory answer for an inbound destination reference. {@code beneficiaryAccountId} is
 * who will be credited or who owns the terminal. {@code policy} decides escrow versus
 * immediate credit, so that choice is data, not a market branch in the aggregate.
 */
public record ResolvedAccount(String accountRef, String beneficiaryAccountId, DestinationPolicy policy) {
    public ResolvedAccount {
        if (accountRef == null || accountRef.isBlank()) {
            throw new IllegalArgumentException("accountRef is required");
        }
        if (beneficiaryAccountId == null || beneficiaryAccountId.isBlank()) {
            throw new IllegalArgumentException("beneficiaryAccountId is required");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy is required");
        }
    }

    /** Who gets the money once nothing stands in the way. */
    public String payoutAccount() {
        return needsAcceptance() ? policy.settlementAccountRef() : beneficiaryAccountId;
    }

    public boolean needsAcceptance() {
        return policy.acceptance() != AcceptanceRequirement.NONE;
    }
}
