package com.fintech.payments.routing;

import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;

/**
 * What the engine needs from a payment. {@code institutionGroup} is the policy's grouping
 * of the destination institution, used only when no institution-level rule matches.
 */
public record RouteRequest(Market market, InstitutionId institutionId, String institutionGroup, long amountMinor) {
    public RouteRequest {
        if (market == null || institutionId == null) {
            throw new IllegalArgumentException("market and institution are required");
        }
        if (institutionGroup == null || institutionGroup.isBlank()) {
            throw new IllegalArgumentException("institution group is required");
        }
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }
}
