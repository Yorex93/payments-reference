package com.fintech.payments.outbound.store;

import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.memory.Rollback;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.OptimisticLockException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Demo {@link PaymentIntentRepository}. */
public class InMemoryPaymentIntentRepository implements PaymentIntentRepository, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<UUID, PaymentIntent> intents = new ConcurrentHashMap<>();
    private final EventLog events;

    public InMemoryPaymentIntentRepository(EventLog events) {
        this.events = events;
    }

    @Override
    public void insert(Change<PaymentIntent> change) {
        commits.write(() -> {
            var intent = change.state();
            change.requireComplete(intent.id(), 0, intent.version());
            var command = Commands.current();
            if (intents.putIfAbsent(intent.id(), intent) != null) {
                throw new IllegalStateException("duplicate payment intent " + intent.id());
            }
            change.events().forEach(event -> events.append(event, command));
        });
    }

    @Override
    public void update(Change<PaymentIntent> change, long expectedVersion) {
        commits.write(() -> {
            var intent = change.state();
            var command = Commands.current();
            var current = get(intent.id());
            if (current.version() != expectedVersion) {
                throw new OptimisticLockException(intent.id(), expectedVersion, current.version());
            }
            change.requireComplete(intent.id(), expectedVersion + 1, intent.version());
            intents.put(intent.id(), intent);
            change.events().forEach(event -> events.append(event, command));
        });
    }

    @Override
    public PaymentIntent get(UUID id) {
        return commits.read(() -> find(id).orElseThrow(() -> new IllegalArgumentException("unknown payment intent " + id)));
    }

    @Override
    public Optional<PaymentIntent> find(UUID id) {
        return commits.read(() -> Optional.ofNullable(intents.get(id)));
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public synchronized Object snapshot() {
        return Map.copyOf(intents);
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized void restore(Object snapshot) {
        Rollback.restore(intents, (Map<UUID, PaymentIntent>) snapshot);
    }
}
