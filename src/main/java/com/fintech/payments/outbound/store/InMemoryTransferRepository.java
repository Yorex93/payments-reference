package com.fintech.payments.outbound.store;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.memory.Rollback;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.DuplicateKeyException;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.OptimisticLockException;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Demo {@link TransferRepository}. The two maps beside the rows are the unique constraints a
 * database would hold: idempotency key per caller, and our provider reference.
 */
public final class InMemoryTransferRepository implements TransferRepository, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<UUID, Transfer> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UUID> byIdempotency = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UUID> byProviderReference = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> locks = new ConcurrentHashMap<>();
    private final EventLog events;

    public InMemoryTransferRepository(EventLog events) {
        this.events = events;
    }

    @Override
    public void insert(Change<Transfer> change) {
        commits.write(() -> {
            var transfer = change.state();
            change.requireComplete(transfer.id(), 0, transfer.version());
            var command = Commands.current();
            synchronized (lock(transfer.id())) {
                var idempotency = idempotencyKey(transfer.callerId(), transfer.idempotencyKey());
                var existingId = byIdempotency.putIfAbsent(idempotency, transfer.id());
                if (existingId != null) {
                    // Lost a race the service-level lookup did not see. Refuse the second insert.
                    throw new DuplicateKeyException("duplicate idempotency key " + transfer.idempotencyKey().value());
                }
                byProviderReference.put(transfer.providerReference(), transfer.id());
                byId.put(transfer.id(), transfer);
                change.events().forEach(event -> events.append(event, command));
            }
        });
    }

    @Override
    public Transfer get(UUID id) {
        return commits.read(() -> {
            var row = byId.get(id);
            if (row == null) {
                throw new NotFoundException("unknown transfer " + id);
            }
            return row;
        });
    }

    @Override
    public void update(Change<Transfer> change, long expectedVersion) {
        commits.write(() -> {
            var command = Commands.current();
            var transfer = change.state();
            synchronized (lock(transfer.id())) {
                var current = get(transfer.id());
                if (current.version() != expectedVersion) {
                    // Another writer committed. Do not store a decision built from a stale read.
                    throw new OptimisticLockException(transfer.id(), expectedVersion, current.version());
                }
                change.requireComplete(transfer.id(), expectedVersion + 1, transfer.version());
                byId.put(transfer.id(), transfer);
                change.events().forEach(event -> events.append(event, command));
            }
        });
    }

    @Override
    public Optional<Transfer> findByIdempotency(String callerId, IdempotencyKey idempotencyKey) {
        return commits.read(() -> {
            var id = byIdempotency.get(idempotencyKey(callerId, idempotencyKey));
            return id == null ? Optional.empty() : Optional.of(get(id));
        });
    }

    @Override
    public Optional<Transfer> findByProviderReference(String providerReference) {
        return commits.read(() -> {
            var id = byProviderReference.get(providerReference);
            return id == null ? Optional.empty() : Optional.of(get(id));
        });
    }

    @Override
    public void eachDueForStatusCheck(Instant now, Consumer<UUID> action) {
        matching(row -> (row.state() == TransferState.PENDING || row.state() == TransferState.UNKNOWN)
                && (row.nextStatusCheckAt() == null || !row.nextStatusCheckAt().isAfter(now)))
                .stream().sorted(Comparator.comparing(Transfer::nextStatusCheckAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(row -> action.accept(row.id()));
    }

    @Override
    public Map<UUID, String> providersToAsk(List<UUID> transferIds) {
        var providers = new HashMap<UUID, String>();
        for (var id : transferIds) {
            get(id).attempts().stream().filter(attempt -> attempt.state().open()).forEach(attempt -> providers.put(id, attempt.providerCode()));
        }
        return providers;
    }

    @Override
    public void eachIdle(Set<TransferState> states, Instant since, Consumer<UUID> action) {
        eachIdleTransfer(states, since, row -> action.accept(row.id()));
    }

    @Override
    public void eachIdleTransfer(Set<TransferState> states, Instant since, Consumer<Transfer> action) {
        matching(row -> states.contains(row.state()) && !row.updatedAt().isAfter(since)).forEach(action);
    }

    @Override
    public void eachOpenSince(Set<TransferState> states, Instant createdBy, Consumer<Transfer> action) {
        matching(row -> states.contains(row.state()) && !row.createdAt().isAfter(createdBy)).forEach(action);
    }

    @Override
    public void eachDisputed(Consumer<Transfer> action) {
        matching(Transfer::disputed).forEach(action);
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<Transfer> action) {
        matching(row -> !row.updatedAt().isBefore(since)).forEach(action);
    }

    /** A copy, so that the action runs without holding the lock. */
    private List<Transfer> matching(Predicate<Transfer> condition) {
        return commits.read(() -> byId.values().stream().filter(condition).toList());
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public synchronized Object snapshot() {
        return new Snapshot(Map.copyOf(byId), Map.copyOf(byIdempotency), Map.copyOf(byProviderReference));
    }

    @Override
    public synchronized void restore(Object snapshot) {
        var saved = (Snapshot) snapshot;
        // Indexes first, so an index entry never points at a row that is already gone.
        Rollback.restore(byIdempotency, saved.byIdempotency());
        Rollback.restore(byProviderReference, saved.byProviderReference());
        Rollback.restore(byId, saved.byId());
    }

    private record Snapshot(
            Map<UUID, Transfer> byId,
            Map<String, UUID> byIdempotency,
            Map<String, UUID> byProviderReference
    ) {
    }

    private Object lock(UUID id) {
        return locks.computeIfAbsent(id, ignored -> new Object());
    }

    private static String idempotencyKey(String callerId, IdempotencyKey key) {
        return callerId + "|" + key.value();
    }
}
