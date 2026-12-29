/**
 * Java 25 concurrency and provider-resilience helpers.
 *
 * <p>Virtual threads run independent prepare checks and detached provider calls.
 * A per-provider {@code Semaphore} bulkhead keeps one slow scheme from occupying every
 * worker. Correlation ids travel in a {@code ScopedValue}, not a {@code ThreadLocal}:
 * a virtual thread that inherited a thread-local would pin that map for the life of a
 * carrier, and a forgotten {@code remove} would leak.
 *
 * <p>Database writes stay on the caller, outside any provider call. A user wait budget
 * may expire and return {@code PROCESSING} without cancelling the in-flight provider
 * socket. This package does not own aggregates or ledger keys.
 */
package com.fintech.payments.runtime;
