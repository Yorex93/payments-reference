package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.shared.CommandContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Demo {@link OutboxPort}. Rows are kept after publishing so tests can look at them. */
public final class InMemoryOutbox implements OutboxPort, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final Map<UUID, OutboxMessage> messages = new LinkedHashMap<>();
    private final Map<UUID, Instant> retryAt = new HashMap<>();
    private final ConcurrentHashMap<Integer, Lease> leases = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryOutbox() {
        this(Clock.systemUTC());
    }

    public InMemoryOutbox(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void append(OutboxIntent intent, CommandContext command) {
        commits.write(() -> {
            var stream = intent.stream();
            var message = new OutboxMessage(
                    UUID.randomUUID(), OutboxPort.partitionOf(stream), stream, intent, command, clock.instant(), 0, false);
            messages.put(message.id(), message);
        });
    }

    @Override
    public List<Integer> readyPartitions() {
        return ready().stream().map(OutboxMessage::partition).distinct().toList();
    }

    @Override
    public boolean lease(int partition, String owner, Duration duration) {
        var now = clock.instant();
        var current = leases.compute(partition, (ignored, lease) ->
                lease == null || lease.owner().equals(owner) || !lease.until().isAfter(now)
                        ? new Lease(owner, now.plus(duration))
                        : lease);
        return current.owner().equals(owner);
    }

    @Override
    public void release(int partition, String owner) {
        leases.computeIfPresent(partition, (ignored, lease) -> lease.owner().equals(owner) ? null : lease);
    }

    @Override
    public List<OutboxMessage> ready(int partition, int limit) {
        return ready().stream().filter(message -> message.partition() == partition).limit(limit).toList();
    }

    @Override
    public void markPublished(Collection<OutboxMessage> published) {
        commits.write(() -> {
            for (var message : published) {
                replace(message, 0, true);
                retryAt.remove(message.id());
            }
        });
    }

    @Override
    public void postpone(OutboxMessage message, Instant until) {
        commits.write(() -> {
            replace(message, 1, false);
            retryAt.put(message.id(), until);
        });
    }

    @Override
    public List<Failing> failing(int limit) {
        return unpublished().stream().filter(message -> message.attempts() >= FAILING_AFTER)
                .sorted(Comparator.comparing(message -> !isMoney(message))).limit(limit)
                .map(message -> new Failing(message.id(), message.stream(), storedName(message.intent()), message.attempts(), message.createdAt(),
                        message.intent().posting()))
                .toList();
    }

    @Override
    public boolean setAside(UUID id, String actor, String note) {
        var failing = unpublished().stream().filter(message -> message.id().equals(id) && message.attempts() >= FAILING_AFTER).findFirst();
        failing.ifPresent(message -> markPublished(List.of(message)));
        return failing.isPresent();
    }

    private static String storedName(OutboxIntent intent) {
        return intent.getClass().getSimpleName().replaceAll("(?<=[a-z])(?=[A-Z])", "_").toLowerCase(Locale.ROOT);
    }

    @Override
    public Backlog backlog() {
        var waiting = unpublished();
        return new Backlog(waiting.size(), oldest(waiting, InMemoryOutbox::isMoney), oldest(waiting, message -> !isMoney(message)));
    }

    private Duration oldest(List<OutboxMessage> waiting, Predicate<OutboxMessage> kind) {
        return waiting.stream().filter(kind).findFirst().map(message -> Duration.between(message.createdAt(), clock.instant())).orElse(Duration.ZERO);
    }

    private static boolean isMoney(OutboxMessage message) {
        return OutboxPort.isMoney(message.stream());
    }

    public List<OutboxMessage> unpublished() {
        return commits.read(() -> messages.values().stream().filter(message -> !message.published()).toList());
    }

    public List<OutboxMessage> all() {
        return commits.read(() -> List.copyOf(messages.values()));
    }

    private List<OutboxMessage> ready() {
        return commits.read(() -> {
            var now = clock.instant();
            var waiting = new HashSet<String>();
            var ready = new ArrayList<OutboxMessage>();
            for (var message : messages.values()) {
                if (message.published() || waiting.contains(message.stream())) {
                    continue;
                }
                if (retryAt.getOrDefault(message.id(), now).isAfter(now)) {
                    waiting.add(message.stream());
                } else {
                    ready.add(message);
                }
            }
            return ready;
        });
    }

    private void replace(OutboxMessage message, int moreAttempts, boolean published) {
        messages.computeIfPresent(message.id(), (id, stored) -> new OutboxMessage(
                id, stored.partition(), stored.stream(), stored.intent(), stored.command(), stored.createdAt(),
                stored.attempts() + moreAttempts, published));
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public Object snapshot() {
        return new LinkedHashMap<>(messages);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restore(Object snapshot) {
        messages.clear();
        messages.putAll((Map<UUID, OutboxMessage>) snapshot);
    }

    private record Lease(String owner, Instant until) {
    }
}
