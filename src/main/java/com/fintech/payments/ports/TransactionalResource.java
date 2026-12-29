package com.fintech.payments.ports;

/**
 * An in-memory store that can snapshot and restore itself so
 * {@link TransactionRunner} can roll back a failed multi-write.
 */
public interface TransactionalResource {
    /** Called once by the transaction runner, so its stores commit and hide writes together. */
    void shareLock(CommitLock lock);

    Object snapshot();

    void restore(Object snapshot);
}
