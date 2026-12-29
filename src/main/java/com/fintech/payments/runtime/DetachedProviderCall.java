package com.fintech.payments.runtime;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs a provider call on a virtual thread that outlives the caller's wait budget.
 *
 * <p>The user wait is short: when it expires the API returns {@code PROCESSING} and
 * the payment stays in flight. The provider HTTP timeout is longer and belongs to the
 * detached thread. Expiring the user wait does <em>not</em> cancel the future, because
 * cancelling would close an in-flight provider socket after the request may already
 * have been written. A late response is applied under the aggregate's optimistic lock,
 * which is how it races a webhook or a status query without sending twice.
 */
public final class DetachedProviderCall {
    private DetachedProviderCall() {
    }

    public static <T> Handle<T> start(Supplier<T> providerCall) {
        var carried = Commands.carrying(providerCall::get);
        var future = new CompletableFuture<T>();
        Thread.ofVirtual().name("provider-call-", 0).start(() -> {
            try {
                future.complete(carried.call());
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return new Handle<>(future);
    }

    public record Handle<T>(CompletableFuture<T> future) {
        /**
         * Waits up to {@code userBudget}. A timeout returns empty and leaves the provider
         * call running. The future is not cancelled.
         */
        public T await(Duration userBudget) throws TimeoutException {
            try {
                return future.get(userBudget.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                throw timeout;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for provider", interrupted);
            } catch (Exception exception) {
                var cause = exception.getCause() == null ? exception : exception.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException(cause);
            }
        }

        public T join() {
            return future.join();
        }

        public boolean done() {
            return future.isDone();
        }
    }
}
