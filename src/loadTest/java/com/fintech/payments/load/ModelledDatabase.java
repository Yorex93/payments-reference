package com.fintech.payments.load;

import com.fintech.payments.inbound.store.InMemoryIncomingCreditRepository;
import com.fintech.payments.inbound.store.InMemoryInternalCreditRepository;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.store.InMemoryPaymentIntentRepository;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.JobPositions;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.ports.ProviderSwitches;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryJobPositions;
import com.fintech.payments.ports.memory.InMemoryLedgerDifferences;
import com.fintech.payments.ports.memory.InMemoryProviderMessageLog;
import com.fintech.payments.ports.memory.InMemoryProviderSwitches;
import com.fintech.payments.ports.memory.InMemoryReadModel;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.memory.InMemoryCustomerPaymentStore;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.shared.CommandContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * A database with a fixed delay per read and per commit and no limit of its own, so a run
 * shows the limits of the service. It says nothing about how much a real Spanner can take.
 *
 * <p>The demo stores copy every row on each commit to support rollback. That cost grows with
 * the run and would hide everything else, so this commits without a copy and cannot roll back.
 */
final class ModelledDatabase {
    private final Duration read;
    private final Duration commit;
    private final CommitLock lock = new CommitLock();
    private final ThreadLocal<Boolean> inTransaction = ThreadLocal.withInitial(() -> false);

    ModelledDatabase(Duration read, Duration commit) {
        this.read = read;
        this.commit = commit;
    }

    PaymentStores stores() {
        var events = shared(new InMemoryEventLog());
        return new PaymentStores(
                new Transactions(),
                delayed(PaymentIntentRepository.class, shared(new InMemoryPaymentIntentRepository(events))),
                delayed(TransferRepository.class, shared(new InMemoryTransferRepository(events))),
                delayed(IncomingCreditRepository.class, shared(new InMemoryIncomingCreditRepository(events))),
                delayed(InternalCreditRepository.class, shared(new InMemoryInternalCreditRepository(events))),
                new Outbox(),
                delayed(CommandLog.class, shared(new InMemoryCommandLog())),
                delayed(CustomerPaymentStore.class, shared(new InMemoryCustomerPaymentStore())),
                delayed(UnifiedReadModelProjection.class, new InMemoryReadModel()),
                delayed(ProviderMessageLog.class, new InMemoryProviderMessageLog()),
                delayed(ProviderSwitches.class, new InMemoryProviderSwitches()),
                delayed(LedgerDifferences.class, new InMemoryLedgerDifferences(Clock.systemUTC())),
                delayed(JobPositions.class, new InMemoryJobPositions(Clock.systemUTC()))
        );
    }

    private <T extends TransactionalResource> T shared(T store) {
        store.shareLock(lock);
        return store;
    }

    /** Outside a transaction a call is one round trip; a write there is its own commit. */
    private <T> T delayed(Class<T> type, T store) {
        return Delays.before(type, store, method -> {
            if (inTransaction.get()) {
                return Duration.ZERO;
            }
            return method.equals("upsert") ? commit : read;
        });
    }

    private final class Transactions implements TransactionRunner {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            if (inTransaction.get()) {
                return work.get();
            }
            Delays.sleep(commit);
            inTransaction.set(true);
            try {
                return lock.write(work);
            } finally {
                inTransaction.set(false);
            }
        }
    }

    /** Keeps only what is waiting, in order per partition, like the Spanner table. No retries: a load run expects none. */
    private final class Outbox implements OutboxPort {
        private final Map<Integer, ConcurrentSkipListMap<Long, OutboxMessage>> partitions = new ConcurrentHashMap<>();
        private final Map<UUID, Long> positions = new ConcurrentHashMap<>();
        private final Map<Integer, String> owners = new ConcurrentHashMap<>();
        private final AtomicLong position = new AtomicLong();

        @Override
        public void append(OutboxIntent intent, CommandContext command) {
            var stream = intent.stream();
            var partition = OutboxPort.partitionOf(stream);
            var message = new OutboxMessage(UUID.randomUUID(), partition, stream, intent, command, Instant.now(), 0, false);
            var at = position.incrementAndGet();
            positions.put(message.id(), at);
            partitions.computeIfAbsent(partition, ignored -> new ConcurrentSkipListMap<>()).put(at, message);
        }

        @Override
        public List<Integer> readyPartitions() {
            Delays.sleep(read);
            return partitions.entrySet().stream().filter(entry -> !entry.getValue().isEmpty()).map(Map.Entry::getKey).toList();
        }

        @Override
        public boolean lease(int partition, String owner, Duration duration) {
            Delays.sleep(commit);
            return owners.merge(partition, owner, (current, wanted) -> current).equals(owner);
        }

        @Override
        public void release(int partition, String owner) {
            Delays.sleep(commit);
            owners.remove(partition, owner);
        }

        @Override
        public List<OutboxMessage> ready(int partition, int limit) {
            Delays.sleep(read);
            return partitions.get(partition).values().stream().limit(limit).toList();
        }

        @Override
        public void markPublished(Collection<OutboxMessage> messages) {
            Delays.sleep(commit);
            messages.forEach(message -> partitions.get(message.partition()).remove(positions.remove(message.id())));
        }

        @Override
        public void postpone(OutboxMessage message, Instant retryAt) {
            throw new IllegalStateException("a delivery failed under load: " + message.intent());
        }

        @Override
        public List<Failing> failing(int limit) {
            return List.of();
        }

        @Override
        public boolean setAside(UUID id, String actor, String note) {
            return false;
        }

        @Override
        public Backlog backlog() {
            var waiting = new ArrayList<OutboxMessage>();
            partitions.values().forEach(partition -> waiting.addAll(partition.values()));
            return new Backlog(waiting.size(), waiting.stream().map(OutboxMessage::createdAt).min(Instant::compareTo)
                    .map(oldest -> Duration.between(oldest, Instant.now())).orElse(Duration.ZERO));
        }
    }
}
