package com.fintech.payments.runtime;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs independent work with a limit on how much runs at once. {@link #run} waits when the
 * limit is reached, so a caller that streams its work never has more than that in memory.
 * Work that fails is logged and does not affect the rest. {@code close} waits for all of it.
 */
public final class InParallel implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(InParallel.class.getName());

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger failures = new AtomicInteger();
    private final Semaphore slots;

    public InParallel(int limit) {
        this.slots = new Semaphore(limit);
    }

    public void run(Object subject, Runnable work) {
        slots.acquireUninterruptibly();
        executor.execute(() -> {
            try {
                work.run();
            } catch (RuntimeException failure) {
                failures.incrementAndGet();
                // The type only: a message may quote what the customer sent.
                LOG.log(System.Logger.Level.WARNING, () -> "background work failed for " + subject + ": " + failure.getClass().getSimpleName());
            } finally {
                slots.release();
            }
        });
    }

    public int failures() {
        return failures.get();
    }

    @Override
    public void close() {
        executor.close();
    }
}
