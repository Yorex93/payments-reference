package com.fintech.payments.runtime;

import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.CommitUnknownException;
import com.fintech.payments.shared.DuplicateKeyException;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.Principal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Runs a {@link Command}: decide with no transaction open, then commit its state, events,
 * and outbox rows in one short transaction. A version or unique-key conflict decides again
 * from current state with a new unit of work. That is safe because a command makes no
 * outside calls; a flow makes those between commands.
 *
 * <p>When the database does not say whether a commit happened, the command log is asked.
 * If it did, its result is returned. If not, the command decides again, and should the
 * first commit still arrive late, the version checks let only one of them through.
 */
public final class Commands {
    private static final ScopedValue<CommandContext> CURRENT = ScopedValue.newInstance();
    private static final ScopedValue<Caller> CAUSE = ScopedValue.newInstance();

    private final DomainRegistry registry;
    private final TransactionRunner transactions;
    private final OutboxPort outbox;
    private final CommandLog log;
    private final List<CommandInterceptor> interceptors;

    /** @param interceptors wrapped around every attempt, the first one outermost */
    public Commands(
            DomainRegistry registry,
            TransactionRunner transactions,
            OutboxPort outbox,
            CommandLog log,
            List<CommandInterceptor> interceptors
    ) {
        this.registry = registry;
        this.transactions = transactions;
        this.outbox = outbox;
        this.log = log;
        this.interceptors = List.copyOf(interceptors);
    }

    public <P, R> R run(Command<P, R> command, P params, Caller caller) {
        requireNoneRunning("another command");
        var options = command.options();
        var started = System.nanoTime();
        var unclear = new ArrayList<Attempt<P, R>>();
        for (var number = 1; ; number++) {
            var attempt = new Attempt<>(command, params, caller, number);
            try {
                var result = attempt.run();
                // Finding nothing to do may mean that an earlier, unclear attempt did it.
                if (!attempt.wrote) {
                    var earlier = landed(unclear);
                    if (earlier.isPresent()) {
                        return earlier.get().result();
                    }
                }
                return result;
            } catch (OptimisticLockException | DuplicateKeyException | CommitUnknownException failure) {
                if (failure instanceof CommitUnknownException) {
                    unclear.add(attempt);
                }
                var last = number >= options.maxAttempts()
                        || System.nanoTime() - started >= options.retryFor().toNanos();
                if (!last) {
                    backOff(number, failure);
                }
                var landed = landed(unclear);
                if (landed.isPresent()) {
                    return landed.get().result();
                }
                if (last) {
                    throw failure;
                }
            }
        }
    }

    private <P, R> Optional<Attempt<P, R>> landed(List<Attempt<P, R>> unclear) {
        return unclear.stream().filter(attempt -> log.committed(attempt.context.commandId())).findFirst();
    }

    /** Conflicts and unclear commits: the failures after which a command decides again. */
    public static boolean retriable(RuntimeException failure) {
        return failure instanceof OptimisticLockException
                || failure instanceof DuplicateKeyException
                || failure instanceof CommitUnknownException;
    }

    /** One decision and its commit, with its own command id and unit of work. */
    private final class Attempt<P, R> {
        private final Command<P, R> command;
        private final P params;
        private final Caller caller;
        private final int number;
        private final CommandContext context;
        private R decided;
        private boolean wrote;

        private Attempt(Command<P, R> command, P params, Caller caller, int number) {
            this.command = command;
            this.params = params;
            this.caller = caller;
            this.number = number;
            this.context = new CommandContext(
                    UUID.randomUUID(), command.name(), caller.principal(), caller.correlationId(), caller.causationId());
        }

        private R run() {
            Supplier<R> work = this::decideAndCommit;
            for (var interceptor : interceptors.reversed()) {
                var next = work;
                var call = new CommandCall(context, number, params);
                work = () -> interceptor.around(call, next);
            }
            return ScopedValue.where(CURRENT, context)
                    .where(CorrelationContext.CORRELATION_ID, caller.correlationId())
                    .call(work::get);
        }

        private R decideAndCommit() {
            var uow = new UnitOfWork(registry);
            try {
                decided = command.run(caller, params, uow);
            } finally {
                uow.close();
            }
            if (!uow.isEmpty()) {
                transactions.inTransaction(() -> {
                    uow.flush(outbox, context);
                    log.record(context);
                });
                wrote = true;
            }
            return decided;
        }

        private R result() {
            return decided;
        }
    }

    /** Random, so two commands that collided do not wait the same time and collide again. */
    private static void backOff(int attempt, RuntimeException conflict) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, 20L * attempt));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw conflict;
        }
    }

    /** The caller for a flow that starts here. A flow started by a command records it as the cause. */
    public static Caller caller(Principal principal) {
        var cause = CURRENT.isBound() ? CURRENT.get().commandId() : CAUSE.isBound() ? CAUSE.get().causationId() : null;
        return new Caller(principal, correlationId(), cause);
    }

    /** Runs work outside any command so that the flows it starts name {@code caller} as their cause. */
    public static <T> T causedBy(Caller caller, Supplier<T> work) {
        return ScopedValue.where(CAUSE, caller)
                .where(CorrelationContext.CORRELATION_ID, caller.correlationId())
                .call(work::get);
    }

    /**
     * @throws IllegalStateException outside a command, because an event without one could not be attributed
     */
    public static CommandContext current() {
        if (!CURRENT.isBound()) {
            throw new IllegalStateException("no command is running");
        }
        return CURRENT.get();
    }

    /** Guards outside calls: a command may be retried, so it must not make them. */
    public static void requireNoneRunning(String call) {
        if (CURRENT.isBound()) {
            throw new IllegalStateException(
                    call + " was called inside " + CURRENT.get().name() + "; call it from the flow instead");
        }
    }

    /** Captures the current command and correlation id for work that moves to another thread. */
    static <T> Callable<T> carrying(Callable<T> task) {
        var withCommand = task;
        if (CURRENT.isBound()) {
            var running = CURRENT.get();
            withCommand = () -> ScopedValue.where(CURRENT, running).call(task::call);
        }
        if (CAUSE.isBound()) {
            var cause = CAUSE.get();
            var inner = withCommand;
            withCommand = () -> ScopedValue.where(CAUSE, cause).call(inner::call);
        }
        if (!CorrelationContext.bound()) {
            return withCommand;
        }
        var correlationId = CorrelationContext.current();
        var carried = withCommand;
        return () -> CorrelationContext.call(correlationId, carried);
    }

    private static String correlationId() {
        return CorrelationContext.bound() ? CorrelationContext.current() : UUID.randomUUID().toString();
    }
}
