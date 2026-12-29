package com.fintech.payments.inbound.store;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.memory.Rollback;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.DuplicateKeyException;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.OptimisticLockException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Demo {@link IncomingCreditRepository}.
 * {@code byIngress} is the unique {@code (provider, providerRef)} constraint.
 */
public final class InMemoryIncomingCreditRepository implements IncomingCreditRepository, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<UUID, IncomingCredit> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UUID> byIngress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> locks = new ConcurrentHashMap<>();
    private final EventLog events;

    public InMemoryIncomingCreditRepository(EventLog events) {
        this.events = events;
    }

    @Override
    public void insert(Change<IncomingCredit> change) {
        commits.write(() -> {
            var credit = change.state();
            change.requireComplete(credit.id(), 0, credit.version());
            var command = Commands.current();
            synchronized (lock(credit.id())) {
                var ingress = ingressKey(credit.provider(), credit.providerRef());
                if (byIngress.putIfAbsent(ingress, credit.id()) != null) {
                    // Second notification lost the insert race. The first credit stands.
                    throw new DuplicateKeyException("duplicate ingress " + ingress);
                }
                byId.put(credit.id(), credit);
                change.events().forEach(event -> events.append(event, command));
            }
        });
    }

    @Override
    public IncomingCredit get(UUID id) {
        return commits.read(() -> {
            var row = byId.get(id);
            if (row == null) {
                throw new NotFoundException("unknown incoming credit " + id);
            }
            return row;
        });
    }

    @Override
    public void update(Change<IncomingCredit> change, long expectedVersion) {
        commits.write(() -> {
            var credit = change.state();
            var command = Commands.current();
            synchronized (lock(credit.id())) {
                var current = get(credit.id());
                if (current.version() != expectedVersion) {
                    // Accept and timeout (or a second tap) collided. The loser decides again.
                    throw new OptimisticLockException(credit.id(), expectedVersion, current.version());
                }
                change.requireComplete(credit.id(), expectedVersion + 1, credit.version());
                byId.put(credit.id(), credit);
                change.events().forEach(event -> events.append(event, command));
            }
        });
    }

    @Override
    public Optional<IncomingCredit> findByIngress(String provider, String providerRef) {
        return commits.read(() -> {
            var id = byIngress.get(ingressKey(provider, providerRef));
            return id == null ? Optional.empty() : Optional.of(get(id));
        });
    }

    @Override
    public void eachOverdue(Instant now, Consumer<UUID> action) {
        matching(row -> row.state() == IncomingCreditState.AWAITING_ACCEPTANCE && !row.acceptanceDeadline().isAfter(now))
                .forEach(row -> action.accept(row.id()));
    }

    @Override
    public void eachIdle(Set<IncomingCreditState> states, Instant since, Consumer<UUID> action) {
        eachIdleCredit(states, since, row -> action.accept(row.id()));
    }

    @Override
    public void eachIdleCredit(Set<IncomingCreditState> states, Instant since, Consumer<IncomingCredit> action) {
        matching(row -> states.contains(row.state()) && !row.updatedAt().isAfter(since)).forEach(action);
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<IncomingCredit> action) {
        matching(row -> !row.updatedAt().isBefore(since)).forEach(action);
    }

    /** A copy, so that the action runs without holding the lock. */
    private List<IncomingCredit> matching(Predicate<IncomingCredit> condition) {
        return commits.read(() -> byId.values().stream().filter(condition).toList());
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public synchronized Object snapshot() {
        return new Snapshot(Map.copyOf(byId), Map.copyOf(byIngress));
    }

    @Override
    public synchronized void restore(Object snapshot) {
        var saved = (Snapshot) snapshot;
        // Indexes first, so an index entry never points at a row that is already gone.
        Rollback.restore(byIngress, saved.byIngress());
        Rollback.restore(byId, saved.byId());
    }

    private record Snapshot(Map<UUID, IncomingCredit> byId, Map<String, UUID> byIngress) {
    }

    private Object lock(UUID id) {
        return locks.computeIfAbsent(id, ignored -> new Object());
    }

    private static String ingressKey(String provider, String providerRef) {
        return provider + "|" + providerRef;
    }
}
