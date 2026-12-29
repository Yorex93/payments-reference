package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.Versioned;
import com.google.cloud.spanner.Mutation;

import java.util.Optional;
import java.util.UUID;

/** The version rule every aggregate table shares: check the stored version, write the row, append the events. */
abstract class SpannerVersionedStore<T extends Versioned> implements VersionedStore<T> {
    final SpannerTransactions transactions;
    private final EventLog events;
    private final String noun;

    SpannerVersionedStore(SpannerTransactions transactions, EventLog events, String noun) {
        this.transactions = transactions;
        this.events = events;
        this.noun = noun;
    }

    abstract Optional<T> load(UUID id);

    /** @param stored the row being replaced, or null for a new one */
    abstract void write(T next, T stored);

    @Override
    public final T get(UUID id) {
        return load(id).orElseThrow(() -> new NotFoundException("unknown " + noun + " " + id));
    }

    @Override
    public final void insert(Change<T> change) {
        var next = change.state();
        change.requireComplete(next.id(), 0, next.version());
        write(next, null);
        append(change);
    }

    @Override
    public void update(Change<T> change, long expectedVersion) {
        var next = change.state();
        var stored = get(next.id());
        if (stored.version() != expectedVersion) {
            throw new OptimisticLockException(next.id(), expectedVersion, stored.version());
        }
        change.requireComplete(next.id(), expectedVersion + 1, next.version());
        write(next, stored);
        append(change);
    }

    private void append(Change<T> change) {
        var command = Commands.current();
        change.events().forEach(event -> events.append(event, command));
    }

    /** Insert, so that a taken unique key fails the commit instead of replacing a row. */
    static Mutation.WriteBuilder row(String table, Object stored) {
        return stored == null ? Mutation.newInsertBuilder(table) : Mutation.newUpdateBuilder(table);
    }
}
