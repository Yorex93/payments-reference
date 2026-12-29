package com.fintech.payments.ports;

import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Versioned;

import java.util.UUID;

/**
 * What the unit of work needs from a repository. Writes store the change's events in the
 * same transaction as the row, need a running command, and reject events that do not cover
 * every version since the stored one. {@code update} throws {@code OptimisticLockException}
 * when {@code expectedVersion} is stale.
 */
public interface VersionedStore<T extends Versioned> {
    T get(UUID id);

    void insert(Change<T> change);

    void update(Change<T> change, long expectedVersion);
}
