package com.fintech.payments.runtime;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Bounds a call to the outside, whatever the adapter behind it does. The call runs on a thread
 * of its own and is interrupted when time is up. It keeps what it occupies, such as a bulkhead
 * slot, until it has really ended.
 */
public final class Deadline {
    private Deadline() {
    }

    public static <T> T within(Duration limit, String provider, Supplier<T> call) {
        var task = new FutureTask<>(Commands.carrying(call::get));
        Thread.ofVirtual().name("bounded-call-", 0).start(task);
        try {
            return task.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | CancellationException late) {
            task.cancel(true);
            throw new ProviderTimeoutException(provider);
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderTimeoutException(provider);
        } catch (ExecutionException failure) {
            switch (failure.getCause()) {
                case RuntimeException runtime -> throw runtime;
                case Error error -> throw error;
                default -> throw new IllegalStateException(failure.getCause());
            }
        }
    }
}
