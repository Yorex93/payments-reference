package com.fintech.payments.routing;

import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;

import java.util.Set;

/**
 * One provider the policy is willing to use in one market. {@code priority} is lowest-first
 * for {@code PRIORITY} ordering. {@code costMinor} is a demo cost used by {@code LOWEST_COST}.
 * {@code institutions} is the reachability set: a candidate that does not contain the
 * destination institution is not eligible, which is how a wallet provider stays out of a
 * bank-account route without a market {@code if}.
 */
public record ProviderCandidate(
        String providerCode,
        Market market,
        int priority,
        long costMinor,
        long liquidity,
        long minAmountMinor,
        long maxAmountMinor,
        Set<InstitutionId> institutions,
        String group
) {
    public ProviderCandidate {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("providerCode is required");
        }
        if (market == null) {
            throw new IllegalArgumentException("market is required");
        }
        if (priority < 0) {
            throw new IllegalArgumentException("priority must be >= 0");
        }
        if (maxAmountMinor < minAmountMinor) {
            throw new IllegalArgumentException("amount band is inverted");
        }
        if (institutions == null || institutions.isEmpty()) {
            throw new IllegalArgumentException("institutions are required");
        }
        institutions = Set.copyOf(institutions);
        if (group == null || group.isBlank()) {
            throw new IllegalArgumentException("group is required");
        }
    }

    public boolean reaches(InstitutionId institutionId) {
        return institutions.contains(institutionId);
    }

    public boolean amountFits(long amountMinor) {
        return amountMinor >= minAmountMinor && amountMinor <= maxAmountMinor;
    }
}
