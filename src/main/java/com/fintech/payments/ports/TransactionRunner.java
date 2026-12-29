package com.fintech.payments.ports;

import java.util.function.Supplier;

/**
 * Tiny programmatic transaction scope. Use cases wrap aggregate writes here and keep
 * provider, screening, and core-banking calls outside the scope. There is no
 * {@code @Transactional} over an HTTP request: a provider socket must never sit inside
 * a database transaction. Throw {@code CommitUnknownException} when the database did not say
 * whether the commit happened.
 */
public interface TransactionRunner {
    <T> T inTransaction(Supplier<T> work);

    default void inTransaction(Runnable work) {
        inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
