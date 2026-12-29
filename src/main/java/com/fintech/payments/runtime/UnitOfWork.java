package com.fintech.payments.runtime;

import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Versioned;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What one attempt of one command wants to commit. {@link Commands} creates a new one for
 * every attempt, so a lost attempt leaves nothing behind. Reads go to the repositories and
 * do not see what is pending here; keep using the state that {@code save} returns.
 */
public final class UnitOfWork {
    private final DomainRegistry registry;
    private final Map<UUID, Pending<?>> pending = new LinkedHashMap<>();
    private final List<OutboxIntent> intents = new ArrayList<>();
    private volatile boolean closed;

    UnitOfWork(DomainRegistry registry) {
        this.registry = registry;
    }

    /**
     * Inserts or updates, depending on the version. Saving the same model again keeps every
     * event and writes the last state once.
     */
    public <T extends Versioned> T save(Change<T> change) {
        requireOpen();
        var model = change.state();
        var store = registry.storeFor(model);
        var earlier = pending.get(model.id());
        if (earlier == null) {
            // The row must still hold the version before the first event.
            pending.put(model.id(), new Pending<>(store, change.events().getFirst().aggregateVersion() - 1, change));
        } else {
            pending.put(model.id(), new Pending<>(store, earlier.expectedVersion(), earlier.followedBy(change)));
        }
        return change.state();
    }

    /** Work for the relay to deliver after the commit. */
    public void enqueue(OutboxIntent intent) {
        requireOpen();
        intents.add(intent);
    }

    /** Called when the command returns, so a leaked reference cannot collect changes that nobody commits. */
    void close() {
        closed = true;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("this unit of work ended with its command");
        }
    }

    boolean isEmpty() {
        return pending.isEmpty() && intents.isEmpty();
    }

    void flush(OutboxPort outbox, CommandContext command) {
        pending.values().forEach(Pending::write);
        intents.forEach(intent -> outbox.append(intent, command));
    }

    private record Pending<T extends Versioned>(VersionedStore<T> store, long expectedVersion, Change<T> change) {
        <N extends Versioned> Change<N> followedBy(Change<N> next) {
            if (next.events().getFirst().aggregateVersion() != change.state().version() + 1) {
                throw new IllegalStateException("the second save of " + next.state().id() + " must start from the first");
            }
            var events = new ArrayList<DomainEvent>(change.events());
            events.addAll(next.events());
            return new Change<>(next.state(), events);
        }

        void write() {
            if (expectedVersion < 0) {
                store.insert(change);
            } else {
                store.update(change, expectedVersion);
            }
        }
    }
}
