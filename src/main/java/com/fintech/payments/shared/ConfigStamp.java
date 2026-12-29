package com.fintech.payments.shared;

/**
 * The configuration the caller believed was in force at prepare time: snapshot, bundle,
 * market, the routing rule that matched, the level, and the policy version. Copied onto
 * the transfer and the credit so a later change to live routing does not rewrite history.
 */
public record ConfigStamp(
        String snapshotVersion,
        String bundleVersion,
        Market market,
        String routingRuleId,
        String matchedLevel,
        int routerPolicyVersion
) {
    public ConfigStamp {
        snapshotVersion = require(snapshotVersion, "snapshotVersion");
        bundleVersion = require(bundleVersion, "bundleVersion");
        if (market == null) {
            throw new IllegalArgumentException("market is required");
        }
        routingRuleId = require(routingRuleId, "routingRuleId");
        matchedLevel = require(matchedLevel, "matchedLevel");
        if (routerPolicyVersion < 1) {
            throw new IllegalArgumentException("routerPolicyVersion must be >= 1");
        }
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.strip();
    }
}
