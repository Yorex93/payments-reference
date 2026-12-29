package com.fintech.payments.runtime;

import java.util.concurrent.Callable;

/**
 * Correlation and trace id for the current payment command.
 *
 * <p>The value lives in a {@link ScopedValue}, not a {@link ThreadLocal}. Virtual threads
 * are cheap to create and expensive to clean: a thread-local left behind on a pooled
 * carrier leaks, and a thread-local copied onto every virtual thread multiplies that
 * map. A scoped binding ends when the {@code call} returns, including on a child
 * virtual thread that rebound the same value.
 */
public final class CorrelationContext {
    public static final ScopedValue<String> CORRELATION_ID = ScopedValue.newInstance();

    private CorrelationContext() {
    }

    public static String current() {
        return CORRELATION_ID.orElse("none");
    }

    public static boolean bound() {
        return CORRELATION_ID.isBound();
    }

    public static <T> T call(String correlationId, Callable<T> action) {
        if (correlationId == null || correlationId.isBlank()) {
            throw new IllegalArgumentException("correlation id is required");
        }
        try {
            return ScopedValue.where(CORRELATION_ID, correlationId).call(action::call);
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    public static void run(String correlationId, Runnable action) {
        call(correlationId, () -> {
            action.run();
            return null;
        });
    }
}
