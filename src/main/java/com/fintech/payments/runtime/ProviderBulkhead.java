package com.fintech.payments.runtime;

import java.util.concurrent.atomic.LongAdder;
import java.util.Map;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Per-provider concurrency limit. Each provider code has its own {@link Semaphore} with
 * a bounded permit count and an acquire timeout.
 *
 * <p>A slow or degraded scheme can occupy only its own permits. Other providers keep
 * their own bulkheads, so one timeout storm cannot starve the rest of the platform.
 * The acquire timeout fails closed: waiting forever would turn a bulkhead into a queue
 * that still exhausts the caller.
 */
public final class ProviderBulkhead {
    private static final Duration CONGESTED_FOR = Duration.ofSeconds(10);

    private final int permits;
    private final ConcurrentHashMap<String, Long> congested = new ConcurrentHashMap<>();
    private final Duration acquireTimeout;
    private final Map<String, Integer> limits;
    private final ConcurrentHashMap<String, Semaphore> bulkheads = new ConcurrentHashMap<>();
    private final LongAdder refused = new LongAdder();

    /**
     * @param permits calls at once to a provider that {@code limits} does not name
     * @param limits  by provider code
     */
    public ProviderBulkhead(int permits, Duration acquireTimeout, Map<String, Integer> limits) {
        if (permits < 1 || limits.values().stream().anyMatch(limit -> limit < 1)) {
            throw new IllegalArgumentException("bulkhead permits must be positive");
        }
        if (acquireTimeout == null || acquireTimeout.isNegative() || acquireTimeout.isZero()) {
            throw new IllegalArgumentException("bulkhead acquire timeout must be positive");
        }
        this.permits = permits;
        this.acquireTimeout = acquireTimeout;
        this.limits = Map.copyOf(limits);
    }

    public <T> T call(String providerCode, Supplier<T> action) {
        try {
            return call(providerCode, bulkheads.computeIfAbsent(providerCode, ignored -> new Semaphore(limit(providerCode))), true, action);
        } catch (BulkheadRejectedException rejected) {
            refused.increment();
            throw rejected;
        }
    }

    /**
     * Status queries get slots of their own, a quarter as many again, so a backlog of
     * questions cannot keep new payments from being sent.
     */
    public <T> T query(String providerCode, Supplier<T> action) {
        // After one question has waited in vain the others do not wait: recovery may have thousands, and its
        // workers are shared with the providers that do answer. Status checks have their own and ask again.
        var since = congested.get(providerCode);
        var patient = since == null || System.nanoTime() - since > CONGESTED_FOR.toNanos();
        try {
            return call(providerCode, bulkheads.computeIfAbsent(providerCode + ":status",
                    ignored -> new Semaphore(questionsAtOnce(providerCode), true)), patient, action);
        } catch (BulkheadRejectedException rejected) {
            if (patient) {
                congested.put(providerCode, System.nanoTime());
            }
            throw rejected;
        }
    }

    public int questionsAtOnce(String providerCode) {
        return Math.max(1, limit(providerCode) / 4);
    }

    private <T> T call(String providerCode, Semaphore semaphore, boolean patient, Supplier<T> action) {
        boolean acquired;
        try {
            // Without a time it would overtake those that wait, and a long backlog of questions leaves no gap for them.
            acquired = patient ? semaphore.tryAcquire(acquireTimeout.toMillis(), TimeUnit.MILLISECONDS) : semaphore.tryAcquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BulkheadRejectedException(providerCode);
        }
        if (!acquired) {
            throw new BulkheadRejectedException(providerCode);
        }
        try {
            return action.get();
        } finally {
            semaphore.release();
        }
    }

    public int availablePermits(String providerCode) {
        var semaphore = bulkheads.get(providerCode);
        return semaphore == null ? limit(providerCode) : semaphore.availablePermits();
    }

    /** Payments that found no free slot in time. Questions are asked again and do not count. While this grows, payments are failing for lack of capacity. */
    public long refused() {
        return refused.sum();
    }

    private int limit(String providerCode) {
        return limits.getOrDefault(providerCode, permits);
    }
}
