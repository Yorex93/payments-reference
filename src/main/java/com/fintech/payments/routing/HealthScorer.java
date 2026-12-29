package com.fintech.payments.routing;

import com.fintech.payments.shared.InstitutionId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Sliding-window health for routing, kept per provider and per provider-institution pair.
 *
 * <p>Two windows exist because a fault is not always the provider's. A
 * {@link FaultClass#PROVIDER_FAULT} debits both windows, so the provider drops for every
 * destination. A {@link FaultClass#DESTINATION_FAULT} debits only the pair, so one
 * institution that rejects payments cannot mark the provider {@code DOWN} for everyone else.
 * The state used for a route is the worse of the two rates.
 *
 * <p>Samples are forgotten after a while. A provider that is {@code DOWN} gets no payments and
 * so no new samples, and would otherwise never come back. Each instance keeps its own windows.
 */
public final class HealthScorer {
    public static final int DEMO_WINDOW = 20;
    public static final int DEMO_MIN_SAMPLES = 10;
    public static final Duration DEMO_FORGET_AFTER = Duration.ofMinutes(1);
    private static final double DOWN_BELOW = 0.50;
    private static final double DEGRADED_BELOW = 0.80;

    private final Clock clock;
    private final int window;
    private final int minSamples;
    private final Duration forgetAfter;
    private final Map<String, Deque<Sample>> windows = new HashMap<>();

    /**
     * @param window      how many of the latest samples count
     * @param minSamples  below this there is {@link HealthState#INSUFFICIENT_DATA}, which is still routable
     * @param forgetAfter how old a sample may be. Also how long a {@code DOWN} provider is left alone
     */
    public HealthScorer(Clock clock, int window, int minSamples, Duration forgetAfter) {
        if (minSamples < 1 || window < minSamples || !forgetAfter.isPositive()) {
            throw new IllegalArgumentException("health needs a window of at least minSamples, and samples that last");
        }
        this.clock = clock;
        this.window = window;
        this.minSamples = minSamples;
        this.forgetAfter = forgetAfter;
    }

    public synchronized void record(String providerCode, InstitutionId institutionId, boolean success, FaultClass fault) {
        if (success || fault == FaultClass.PROVIDER_FAULT) {
            push(providerCode, success);
        }
        push(pairKey(providerCode, institutionId), success);
    }

    public synchronized HealthState state(String providerCode, InstitutionId institutionId) {
        var rate = rate(providerCode, institutionId);
        if (rate.isEmpty()) {
            return HealthState.INSUFFICIENT_DATA;
        }
        if (rate.getAsDouble() < DOWN_BELOW) {
            return HealthState.DOWN;
        }
        return rate.getAsDouble() < DEGRADED_BELOW ? HealthState.DEGRADED : HealthState.HEALTHY;
    }

    public synchronized double rankingScore(String providerCode, InstitutionId institutionId) {
        return rate(providerCode, institutionId).orElse(1.0);
    }

    private void push(String key, boolean success) {
        var samples = windows.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        samples.addLast(new Sample(clock.instant(), success));
        while (samples.size() > window) {
            samples.removeFirst();
        }
    }

    /** The worse of the two windows. Empty when neither has enough samples. */
    private OptionalDouble rate(String providerCode, InstitutionId institutionId) {
        var provider = rate(providerCode);
        var pair = rate(pairKey(providerCode, institutionId));
        if (provider.isEmpty() || pair.isEmpty()) {
            return provider.isEmpty() ? pair : provider;
        }
        return OptionalDouble.of(Math.min(provider.getAsDouble(), pair.getAsDouble()));
    }

    private OptionalDouble rate(String key) {
        var samples = windows.get(key);
        if (samples == null) {
            return OptionalDouble.empty();
        }
        var oldest = clock.instant().minus(forgetAfter);
        while (!samples.isEmpty() && !samples.getFirst().at().isAfter(oldest)) {
            samples.removeFirst();
        }
        return samples.size() < minSamples
                ? OptionalDouble.empty()
                : samples.stream().mapToInt(sample -> sample.success() ? 1 : 0).average();
    }

    private static String pairKey(String providerCode, InstitutionId institutionId) {
        return providerCode + "|" + institutionId.value();
    }

    private record Sample(Instant at, boolean success) {
    }
}
