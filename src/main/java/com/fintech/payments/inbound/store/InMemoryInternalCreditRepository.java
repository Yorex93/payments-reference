package com.fintech.payments.inbound.store;

import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.memory.Rollback;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.DuplicateKeyException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Demo {@link InternalCreditRepository}, keyed by source transfer. */
public final class InMemoryInternalCreditRepository implements InternalCreditRepository, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<UUID, InternalCredit> bySource = new ConcurrentHashMap<>();
    private final EventLog events;

    public InMemoryInternalCreditRepository(EventLog events) {
        this.events = events;
    }

    @Override
    public void insert(Change<InternalCredit> change) {
        commits.write(() -> {
            var credit = change.state();
            var command = Commands.current();
            change.requireComplete(credit.id(), 0, credit.version());
            if (bySource.putIfAbsent(credit.sourceTransferId(), credit) != null) {
                throw new DuplicateKeyException("book transfer already credited: " + credit.sourceTransferId());
            }
            change.events().forEach(event -> events.append(event, command));
        });
    }

    @Override
    public InternalCredit get(UUID id) {
        return all().stream().filter(credit -> credit.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown internal credit " + id));
    }

    @Override
    public Optional<InternalCredit> findBySourceTransfer(UUID transferId) {
        return commits.read(() -> Optional.ofNullable(bySource.get(transferId)));
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<InternalCredit> action) {
        commits.read(() -> bySource.values().stream().filter(row -> !row.creditedAt().isBefore(since)).toList()).forEach(action);
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public Object snapshot() {
        return Map.copyOf(bySource);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restore(Object snapshot) {
        Rollback.restore(bySource, (Map<UUID, InternalCredit>) snapshot);
    }
}
