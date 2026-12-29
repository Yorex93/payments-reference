package com.fintech.payments.load;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.IntToLongFunction;

/**
 * Starts work at a fixed rate, whether or not earlier work has finished, as customers do.
 * Each request is timed from when it was due, so time spent waiting for a slow system counts.
 */
final class Load {
    /** @param seconds from the first start to the last finish */
    record Result(int requests, long errors, double seconds, long p50, long p95, long p99, String firstError) {
        double perSecond() {
            return (requests - errors) / seconds;
        }
    }

    private Load() {
    }

    static Result atRate(int perSecond, Duration length, IntConsumer request) {
        var requests = Math.toIntExact(perSecond * length.toSeconds());
        var interval = 1_000_000_000L / perSecond;
        return run(requests, index -> index * interval, requests, request);
    }

    /** A fixed number of clients, each starting again as soon as it is done: finds the ceiling. */
    static Result withClients(int clients, int requests, IntConsumer request) {
        return run(requests, null, clients, request);
    }

    private static Result run(int requests, IntToLongFunction due, int clients, IntConsumer request) {
        var millis = new long[requests];
        var errors = new ConcurrentLinkedQueue<Throwable>();
        var next = new AtomicLong();
        var started = System.nanoTime();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var client = 0; client < clients; client++) {
                executor.submit(() -> {
                    for (int index; (index = (int) next.getAndIncrement()) < requests; ) {
                        var from = System.nanoTime();
                        if (due != null) {
                            from = started + due.applyAsLong(index);
                            Delays.sleep(Duration.ofNanos(Math.max(0, from - System.nanoTime())));
                        }
                        try {
                            request.accept(index);
                        } catch (Throwable failure) {
                            errors.add(failure);
                        }
                        millis[index] = (System.nanoTime() - from) / 1_000_000;
                    }
                });
            }
        }
        var seconds = (System.nanoTime() - started) / 1e9;
        Arrays.sort(millis);
        return new Result(requests, errors.size(), seconds,
                percentile(millis, 50), percentile(millis, 95), percentile(millis, 99),
                errors.isEmpty() ? null : errors.peek().toString());
    }

    private static long percentile(long[] sorted, int percent) {
        return sorted[Math.min(sorted.length - 1, sorted.length * percent / 100)];
    }
}
