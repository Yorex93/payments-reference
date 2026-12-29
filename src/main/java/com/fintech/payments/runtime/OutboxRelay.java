package com.fintech.payments.runtime;

import com.fintech.payments.ports.OutboxDrainer;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.UndeliveredMessages;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Delivers outbox messages: different streams in parallel, one stream in order. Run as many
 * instances as needed; a partition lease keeps them off each other's messages.
 *
 * <p>Delivery is at least once. A worker that stops before marking its messages, or that
 * outlives its lease, causes a repeat, so every delivery must be safe to repeat. A failed
 * message is retried with a growing delay and never dropped: it may be money. Its own
 * stream waits behind it and all others carry on.
 *
 * <p>Money and everything else each leave a quarter of the deliveries to the other. A slow
 * ledger then does not use up the minutes a merchant has to accept a payment.
 */
public final class OutboxRelay implements OutboxDrainer, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(OutboxRelay.class.getName());
    private static final int BATCH = 200;
    private static final ScopedValue<Boolean> DELIVERING = ScopedValue.newInstance();
    /** Longer than any delivery should take, including the ledger's own timeout. */
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(5);

    private final OutboxPort outbox;
    private final Consumer<OutboxMessage> delivery;
    private final Clock clock;
    private final String owner;
    private final Semaphore permits;
    private final Semaphore money;
    private final Semaphore others;
    private final Duration lease;
    private final ConcurrentHashMap<Integer, CompletableFuture<Integer>> working = new ConcurrentHashMap<>();
    private volatile boolean closing;

    /**
     * @param owner       unique per running instance
     * @param concurrency how many deliveries may run at once, across all partitions
     */
    public OutboxRelay(OutboxPort outbox, Consumer<OutboxMessage> delivery, Clock clock, String owner, int concurrency) {
        this(outbox, delivery, clock, owner, concurrency, LEASE);
    }

    /** @param lease renewed for as long as a partition is worked on */
    public OutboxRelay(OutboxPort outbox, Consumer<OutboxMessage> delivery, Clock clock, String owner, int concurrency, Duration lease) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("the relay needs at least one delivery at a time");
        }
        this.outbox = outbox;
        this.delivery = delivery;
        this.clock = clock;
        this.owner = owner;
        this.lease = lease;
        this.permits = new Semaphore(concurrency);
        var mostOfOneKind = Math.max(1, concurrency - Math.max(1, concurrency / 4));
        this.money = new Semaphore(mostOfOneKind);
        this.others = new Semaphore(mostOfOneKind);
    }

    /**
     * Starts delivery in every ready partition that this instance is not working on, and does not
     * wait. A slow delivery then holds back its own partition and no other.
     */
    public void start() {
        begin();
    }

    /** Keeps going until nothing is ready, and waits for it. */
    @Override
    public int drain() {
        if (DELIVERING.isBound()) {
            return 0; // Called from a delivery. Waiting here would be waiting for itself; the pass that runs it goes on.
        }
        var total = 0;
        while (true) {
            var begun = begin();
            for (var partition : begun) {
                total += await(partition);
            }
            if (begun.stream().allMatch(partition -> await(partition) == 0)) {
                return total;
            }
        }
    }

    /** Begins nothing more and waits for what has begun. What is left keeps for the next instance. */
    @Override
    public void close() {
        closing = true;
        working.values().forEach(partition -> partition.handle((_, _) -> null).join());
    }

    /** What is being delivered in the ready partitions, whoever began it. */
    private List<CompletableFuture<Integer>> begin() {
        if (closing) {
            return List.of();
        }
        var all = new ArrayList<CompletableFuture<Integer>>();
        for (var partition : outbox.readyPartitions()) {
            var mine = new CompletableFuture<Integer>();
            var running = working.putIfAbsent(partition, mine);
            all.add(running == null ? mine : running);
            if (running == null) {
                Thread.ofVirtual().name("relay-" + partition).start(() -> work(partition, mine));
            }
        }
        return all;
    }

    private void work(int partition, CompletableFuture<Integer> result) {
        try {
            var delivered = deliverPartition(partition);
            working.remove(partition);
            result.complete(delivered);
        } catch (RuntimeException | Error failure) {
            // The type only, as below. The partition stays ready, so the next pass tries again.
            LOG.log(System.Logger.Level.WARNING, () -> "relay partition " + partition + " failed: " + failure.getClass().getSimpleName());
            working.remove(partition);
            result.completeExceptionally(failure);
        }
    }

    private static int await(CompletableFuture<Integer> partition) {
        try {
            return partition.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException unchecked) {
                throw unchecked;
            }
            throw failure;
        }
    }

    private int deliverPartition(int partition) {
        if (!outbox.lease(partition, owner, lease)) {
            return 0;
        }
        var held = new AtomicBoolean(true);
        var renewal = Thread.ofVirtual().name("relay-lease-" + partition).start(() -> renew(partition, held));
        try {
            var total = 0;
            while (held.get() && !closing) {
                var streams = new LinkedHashMap<String, List<OutboxMessage>>();
                for (var message : outbox.ready(partition, BATCH)) {
                    streams.computeIfAbsent(message.stream(), ignored -> new ArrayList<>()).add(message);
                }
                var tasks = new ArrayList<Callable<List<OutboxMessage>>>();
                streams.values().forEach(messages -> tasks.add(() -> deliverStream(messages, held)));
                var delivered = inParallel(tasks).stream().flatMap(List::stream).toList();
                if (delivered.isEmpty()) {
                    break;
                }
                outbox.markPublished(delivered);
                total += delivered.size();
            }
            return total;
        } finally {
            renewal.interrupt();
            outbox.release(partition, owner);
        }
    }

    /** A slow ledger can make one batch outlast a lease, and another instance would then deliver it too. */
    private void renew(int partition, AtomicBoolean held) {
        try {
            while (held.get()) {
                Thread.sleep(lease.dividedBy(3));
                held.set(outbox.lease(partition, owner, lease));
            }
        } catch (InterruptedException finished) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            held.set(false);
        }
    }

    private List<OutboxMessage> deliverStream(List<OutboxMessage> messages, AtomicBoolean held) {
        var delivered = new ArrayList<OutboxMessage>();
        var ofThisKind = OutboxPort.isMoney(messages.getFirst().stream()) ? money : others;
        ofThisKind.acquireUninterruptibly(); // first, so that whoever waits for its own kind takes no room from the other
        permits.acquireUninterruptibly();
        try {
            for (var message : messages) {
                if (!held.get() || closing) {
                    break;
                }
                try {
                    ScopedValue.where(DELIVERING, true).run(() -> delivery.accept(message));
                } catch (RuntimeException failure) {
                    postpone(message, failure);
                    break;
                }
                delivered.add(message);
            }
        } finally {
            permits.release();
            ofThisKind.release();
        }
        return delivered;
    }

    private void postpone(OutboxMessage message, RuntimeException failure) {
        var seconds = Math.min(MAX_BACKOFF.toSeconds(), 1L << Math.min(message.attempts(), 30));
        outbox.postpone(message, clock.instant().plusSeconds(seconds));
        var level = message.attempts() + 1 >= UndeliveredMessages.FAILING_AFTER ? System.Logger.Level.ERROR : System.Logger.Level.WARNING;
        // The type only: a message may quote what the customer sent.
        LOG.log(level, () -> message.intent().getClass().getSimpleName() + " " + message.id() + " failed "
                + (message.attempts() + 1) + " times, next try in " + seconds + "s: " + failure.getClass().getSimpleName());
    }

    private static <T> List<T> inParallel(List<? extends Callable<T>> tasks) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<T>();
            for (var future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException unchecked) {
                throw unchecked;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure.getCause());
        }
    }
}
