package com.fintech.payments.shared;

import java.util.UUID;

/**
 * The aggregate was written by someone else between read and write. Repositories throw
 * this when {@code expectedVersion} is not the stored version, before anything is kept.
 * Inbound decisions catch it and return {@code Unchanged}, so a lost POS race does not
 * settle or return. Outbound commands decide again from current state, which is safe
 * because they make no provider or ledger calls.
 */
public final class OptimisticLockException extends RuntimeException {
    private final UUID aggregateId;
    private final long expectedVersion;
    private final long actualVersion;

    public OptimisticLockException(UUID aggregateId, long expectedVersion, long actualVersion) {
        super("optimistic lock failed for " + aggregateId
                + ": expected version " + expectedVersion
                + " but was " + actualVersion);
        this.aggregateId = aggregateId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    public UUID aggregateId() {
        return aggregateId;
    }

    public long expectedVersion() {
        return expectedVersion;
    }

    public long actualVersion() {
        return actualVersion;
    }
}
