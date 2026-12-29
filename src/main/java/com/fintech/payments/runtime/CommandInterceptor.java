package com.fintech.payments.runtime;

import java.util.function.Supplier;

/**
 * Wraps every attempt of every command, including its commit, for concerns such as logging,
 * metrics, or permission checks. Call {@code next} once and let its exceptions through:
 * {@link Commands} needs them to decide whether to retry. Throwing after {@code next}
 * returns reports a failure for work that is already committed.
 */
public interface CommandInterceptor {
    <R> R around(CommandCall call, Supplier<R> next);
}
