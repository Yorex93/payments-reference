package com.fintech.payments.bootstrap;

import com.fintech.payments.roles.PaymentsBuilder;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Limits and durations to tune per environment. The README describes each one.
 *
 * @param recoverAfter must be longer than a provider call, or the start is refused
 */
@ConfigurationProperties("payments")
public record PaymentsProperties(
        @DefaultValue Provider provider,
        @DefaultValue Relay relay,
        @DefaultValue Returns returns,
        @DefaultValue Demo demo,
        @DefaultValue Set<String> hotAccounts,
        @DefaultValue("2m") Duration recoverAfter,
        @DefaultValue("15m") Duration quoteValidFor,
        @DefaultValue("15m") Duration acceptanceWindow,
        @DefaultValue("24h") Duration reviewWithin,
        @DefaultValue("24h") Duration giveUpSendingAfter,
        @DefaultValue("5d") Duration confirmWithin,
        @DefaultValue("30m") Duration stuckAfter,
        @DefaultValue("5s") Duration lookupTimeout,
        @DefaultValue("32") int ledgerCheckAtOnce
) {
    /** @param limits calls at once by provider code, where one differs from {@code atOnce} */
    public record Provider(@DefaultValue("32") int atOnce, @DefaultValue("2s") Duration waitForSlot,
                           @DefaultValue("30s") Duration timeout, @DefaultValue Map<String, Integer> limits) {
    }

    public record Relay(@DefaultValue("64") int atOnce) {
    }

    /** @param retryAfter the wait after each failed attempt, so one more attempt than there are entries */
    public record Returns(@DefaultValue({"15m", "1h", "4h", "18h"}) List<Duration> retryAfter) {
    }

    /** @param adapters allows the scripted providers, screening, and accounts beside a real database */
    public record Demo(@DefaultValue("false") boolean adapters) {
    }

    PaymentsBuilder applyTo(PaymentsBuilder builder) {
        return builder.bulkhead(provider.atOnce(), provider.waitForSlot())
                .providerTimeout(provider.timeout())
                .providerLimits(provider.limits())
                .relayConcurrency(relay.atOnce())
                .recoverAfter(recoverAfter)
                .intentTtl(quoteValidFor)
                .acceptanceWindow(acceptanceWindow)
                .returnRetryAfter(returns.retryAfter())
                .reviewWithin(reviewWithin)
                .giveUpSendingAfter(giveUpSendingAfter)
                .confirmWithin(confirmWithin)
                .stuckAfter(stuckAfter)
                .lookupTimeout(lookupTimeout)
                .ledgerCheckAtOnce(ledgerCheckAtOnce)
                .hotAccounts(hotAccounts);
    }
}
