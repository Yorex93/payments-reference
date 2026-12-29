package com.fintech.payments.roles;

import com.fintech.payments.outbound.app.port.QueryProviderStatusUseCase;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.BulkheadRejectedException;
import com.fintech.payments.runtime.InParallel;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

/**
 * Asks providers about the payments they have not settled. Each provider has workers of its own, as many
 * as it takes questions at once. So a slow one is asked about every payment, only later, and one that
 * hangs delays nobody else's.
 */
final class StatusChecks {
    /** For payments that have no provider to ask, but have to be sent to the next one. */
    private static final String NOBODY = "";
    private static final Duration UNTIL_A_SLOT_IS_FREE = Duration.ofMillis(100);
    private static final Duration LONGEST_CALL = Duration.ofSeconds(30);

    private final TransferRepository transfers;
    private final QueryProviderStatusUseCase statusQuery;
    private final ToIntFunction<String> atOnce;
    private final ConcurrentHashMap<String, Thread> running = new ConcurrentHashMap<>();
    private volatile boolean stopping;

    /** @param atOnce how many questions a provider takes at once, by its code */
    StatusChecks(TransferRepository transfers, QueryProviderStatusUseCase statusQuery, ToIntFunction<String> atOnce) {
        this.transfers = transfers;
        this.statusQuery = statusQuery;
        this.atOnce = atOnce;
    }

    /**
     * Starts on what is due, longest due first, and does not wait for the answers. A provider that still has
     * questions from the last time gets no new ones.
     */
    synchronized void start(Instant now) {
        var due = new ArrayList<UUID>();
        transfers.eachDueForStatusCheck(now, due::add);
        var providers = transfers.providersToAsk(due);
        var questions = new LinkedHashMap<String, List<UUID>>();
        due.forEach(id -> questions.computeIfAbsent(providers.getOrDefault(id, NOBODY), _ -> new ArrayList<>()).add(id));
        questions.forEach((provider, ids) -> running.computeIfAbsent(provider,
                _ -> Thread.ofVirtual().name("status-checks-" + provider).unstarted(() -> ask(provider, ids))));
        running.values().stream().filter(thread -> thread.getState() == Thread.State.NEW).forEach(Thread::start);
    }

    private void ask(String provider, List<UUID> ids) {
        try (var work = new InParallel(provider.equals(NOBODY) ? PaymentsScheduler.AT_ONCE : atOnce.applyAsInt(provider))) {
            for (var id : ids) {
                if (stopping) {
                    return;
                }
                work.run(id, () -> query(id));
            }
        } finally {
            running.remove(provider);
        }
    }

    /**
     * Recovery asks the same provider and may have its slots just now. These workers have nothing else to
     * do, so they wait: skipping would go through the whole list and ask about none.
     */
    private void query(UUID id) {
        while (!stopping) {
            try {
                statusQuery.query(id);
                return;
            } catch (BulkheadRejectedException taken) {
                sleep();
            }
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(UNTIL_A_SLOT_IS_FREE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for a slot", interrupted);
        }
    }

    void await() {
        for (var thread : running.values()) {
            join(thread, Duration.ofDays(1));
        }
    }

    /** Asks nothing more. What was not asked stays due. */
    void stop() {
        stopping = true;
    }

    /** Lets the answers that are on their way arrive, after {@link #stop}. */
    void awaitLastAnswers() {
        var until = System.nanoTime() + LONGEST_CALL.toNanos();
        for (var thread : running.values()) {
            join(thread, Duration.ofNanos(Math.max(1, until - System.nanoTime())));
        }
    }

    private static void join(Thread thread, Duration longest) {
        try {
            thread.join(longest);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
