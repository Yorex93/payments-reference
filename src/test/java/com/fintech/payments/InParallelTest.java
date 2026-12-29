package com.fintech.payments;

import com.fintech.payments.runtime.InParallel;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class InParallelTest {
    @Test
    void noMoreThanTheLimitRunAtOnce() {
        var running = new AtomicInteger();
        var most = new AtomicInteger();
        try (var work = new InParallel(3)) {
            for (var task = 0; task < 60; task++) {
                work.run(task, () -> {
                    most.accumulateAndGet(running.incrementAndGet(), Math::max);
                    LockSupport.parkNanos(Duration.ofMillis(2).toNanos());
                    running.decrementAndGet();
                });
            }
        }
        assertEquals(3, most.get());
    }

    /** A message may quote an account number or what a provider sent. */
    @Test
    void aFailureIsCountedAndItsMessageStaysOutOfTheLog() {
        var logged = new StringBuffer();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                logged.append(entry.getMessage()).append(entry.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var log = Logger.getLogger(InParallel.class.getName());
        log.addHandler(handler);
        var work = new InParallel(1);
        try (work) {
            work.run("demo-subject", () -> {
                throw new IllegalStateException("account 0001112223");
            });
        } finally {
            log.removeHandler(handler);
        }

        assertEquals(1, work.failures());
        assertFalse(logged.isEmpty());
        assertFalse(logged.toString().contains("0001112223"), logged::toString);
    }
}
