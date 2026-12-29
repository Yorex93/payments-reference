package com.fintech.payments;

import com.fintech.payments.bootstrap.CommandObservations;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.CommandCall;
import com.fintech.payments.runtime.CommandInterceptor;
import com.fintech.payments.runtime.CommandOptions;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.CommitUnknownException;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.Versioned;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins what surrounds a command: interceptors, options, names, unclear commits, deletes,
 * and a unit of work that ends with its attempt.
 */
class CommandPipelineTest {
    private static final Caller CALLER = new Caller(new Principal.SystemJob("test"), "demo-trace", null);

    private final InMemoryOutbox outbox = new InMemoryOutbox();
    private final InMemoryCommandLog log = new InMemoryCommandLog();
    private final InMemoryEventLog events = new InMemoryEventLog();
    private final NoteStore notes = new NoteStore();
    private final InMemoryTransactionRunner transactions = new InMemoryTransactionRunner(notes, events, outbox, log);
    private final List<String> trace = new ArrayList<>();

    @Test
    void interceptorsWrapEveryAttemptWithTheFirstOutermost() {
        var commands = commands(transactions, tracing("outer"), tracing("inner"));
        var tries = new AtomicInteger();

        commands.run(Command.named("Flaky", (caller, params, uow) -> {
            if (tries.incrementAndGet() == 1) {
                throw new OptimisticLockException(UUID.randomUUID(), 0, 1);
            }
            return uow.save(Note.create());
        }), null, CALLER);

        assertEquals(List.of(
                "outer>Flaky#1", "inner>Flaky#1", "inner!", "outer!",
                "outer>Flaky#2", "inner>Flaky#2", "inner<", "outer<"), trace);
    }

    @Test
    void anInterceptorCanRefuseACommandBeforeItRuns() {
        var ran = new AtomicInteger();
        var commands = commands(transactions, new CommandInterceptor() {
            @Override
            public <R> R around(CommandCall call, Supplier<R> next) {
                throw new SecurityException(call.context().principal().reference() + " may not run " + call.context().name());
            }
        });

        var refusal = assertThrows(SecurityException.class, () -> commands.run(
                Command.named("Guarded", (caller, params, uow) -> ran.incrementAndGet()), null, CALLER));
        assertEquals("system:test may not run Guarded", refusal.getMessage());
        assertEquals(0, ran.get());
    }

    @Test
    void aCallDoesNotPrintItsParameters() {
        var seen = new AtomicReference<CommandCall>();
        var commands = commands(transactions, new CommandInterceptor() {
            @Override
            public <R> R around(CommandCall call, Supplier<R> next) {
                seen.set(call);
                return next.get();
            }
        });
        commands.run(Command.named("Private", (caller, params, uow) -> null), "demo-account-number", CALLER);

        assertEquals("demo-account-number", seen.get().params());
        assertFalse(seen.get().toString().contains("demo-account-number"));
    }

    @Test
    void observationsNameTheCommandAndItsOutcome() {
        var registry = ObservationRegistry.create();
        var seen = new ArrayList<String>();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public void onStop(Observation.Context context) {
                seen.add(context.getName() + " " + context.getLowCardinalityKeyValue("command").getValue()
                        + " " + context.getLowCardinalityKeyValue("outcome").getValue());
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
        var commands = commands(transactions, new CommandObservations(registry));
        var tries = new AtomicInteger();
        commands.run(Command.named("Flaky", (caller, params, uow) -> {
            if (tries.incrementAndGet() == 1) {
                throw new OptimisticLockException(UUID.randomUUID(), 0, 1);
            }
            return null;
        }), null, CALLER);
        assertThrows(IllegalStateException.class, () -> commands.run(Command.named("Broken", (caller, params, uow) -> {
            throw new IllegalStateException("demo rule broken");
        }), null, CALLER));

        assertEquals(List.of("payments.command Flaky conflict", "payments.command Flaky success",
                "payments.command Broken failure"), seen);
    }

    @Test
    void aCommandChoosesItsAttempts() {
        assertEquals(1, attemptsUntilGivingUp(CommandOptions.noRetry()));
        assertEquals(5, attemptsUntilGivingUp(new CommandOptions(5, Duration.ofSeconds(30))));
    }

    @Test
    void noNewAttemptStartsAfterTheRetryTimeIsUp() {
        assertEquals(1, attemptsUntilGivingUp(new CommandOptions(5, Duration.ZERO)));
    }

    @Test
    void aLambdaNeedsAName() {
        Command<Void, Void> unnamed = (caller, params, uow) -> null;

        assertThrows(IllegalStateException.class, () -> commands(transactions).run(unnamed, null, CALLER));
        assertEquals("Named", Command.named("Named", unnamed).name());
    }

    @Test
    void aCommitThatLandedUnseenIsReturnedNotRepeated() {
        var runs = new AtomicInteger();
        var stored = commands(new LosesTheAnswer(true)).run(Command.<Void, Note>named("Create", (caller, params, uow) -> {
            runs.incrementAndGet();
            return uow.save(Note.create());
        }), null, CALLER);

        assertEquals(1, runs.get());
        assertEquals(1, notes.rows.size());
        assertEquals(stored, notes.get(stored.id()));
    }

    @Test
    void aCommitThatNeverLandedIsTriedAgain() {
        var runs = new AtomicInteger();
        var stored = commands(new LosesTheAnswer(false)).run(Command.<Void, Note>named("Create", (caller, params, uow) -> {
            runs.incrementAndGet();
            return uow.save(Note.create());
        }), null, CALLER);

        assertEquals(2, runs.get());
        assertEquals(List.of(stored), List.copyOf(notes.rows.values()));
    }

    @Test
    void aCommitThatLandsDuringTheRetryStillReturnsItsResult() {
        var delayed = new AtomicReference<Runnable>();
        TransactionRunner slow = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                delayed.set(() -> transactions.inTransaction(work));
                throw new CommitUnknownException("demo deadline exceeded", null);
            }
        };
        // Like StartAttempt: null means someone else did it, so the caller would not go on.
        var result = commands(slow).run(Command.<Void, Note>named("CreateIfNone", (caller, params, uow) -> {
            if (delayed.get() != null) {
                delayed.get().run();
            }
            return notes.rows.isEmpty() ? uow.save(Note.create()) : null;
        }), null, CALLER);

        assertEquals(List.of(result), List.copyOf(notes.rows.values()));
    }

    @Test
    void anUnclearCommitIsResolvedEvenOnTheLastAttempt() {
        var stored = commands(new LosesTheAnswer(true)).run(new CreateOnce(), null, CALLER);

        assertEquals(stored, notes.get(stored.id()));
    }

    @Test
    void anUnclearCommitThatIsStillUnclearReachesTheCaller() {
        assertThrows(CommitUnknownException.class,
                () -> commands(new LosesTheAnswer(false)).run(new CreateOnce(), null, CALLER));
    }

    @Test
    void aUnitOfWorkEndsWithItsAttempt() {
        var leaked = new AtomicReference<UnitOfWork>();
        commands(transactions).run(Command.named("Leaky", (caller, params, uow) -> {
            leaked.set(uow);
            return uow.save(Note.create());
        }), null, CALLER);

        assertThrows(IllegalStateException.class, () -> leaked.get().save(Note.create()));
        assertThrows(IllegalStateException.class, () -> leaked.get().enqueue(new OutboxIntent.CaptureHold(UUID.randomUUID(), new Money(1, Market.NG.currency()), null, "demo")));
        assertEquals(1, notes.rows.size());
    }

    private Note create(Commands commands) {
        return commands.run(Command.<Void, Note>named("Create", (caller, params, uow) -> uow.save(Note.create())), null, CALLER);
    }

    private int attemptsUntilGivingUp(CommandOptions options) {
        var conflict = new OptimisticLockException(UUID.randomUUID(), 0, 1);
        var runs = new AtomicInteger();
        var thrown = assertThrows(OptimisticLockException.class, () -> commands(transactions).run(new Command<Void, Void>() {
            @Override
            public Void run(Caller caller, Void params, UnitOfWork uow) {
                runs.incrementAndGet();
                throw conflict;
            }

            @Override
            public String name() {
                return "Stubborn";
            }

            @Override
            public CommandOptions options() {
                return options;
            }
        }, null, CALLER));
        assertSame(conflict, thrown);
        return runs.get();
    }

    private Commands commands(TransactionRunner runner, CommandInterceptor... interceptors) {
        return new Commands(new DomainRegistry().register(Note.class, notes), runner, outbox, log, List.of(interceptors));
    }

    private CommandInterceptor tracing(String name) {
        return new CommandInterceptor() {
            @Override
            public <R> R around(CommandCall call, Supplier<R> next) {
                trace.add(name + ">" + call.context().name() + "#" + call.attempt());
                try {
                    var result = next.get();
                    trace.add(name + "<");
                    return result;
                } catch (RuntimeException failure) {
                    trace.add(name + "!");
                    throw failure;
                }
            }
        };
    }

    private static final class CreateOnce implements Command<Void, Note> {
        @Override
        public Note run(Caller caller, Void params, UnitOfWork uow) {
            return uow.save(Note.create());
        }

        @Override
        public CommandOptions options() {
            return CommandOptions.noRetry();
        }
    }

    /** The first commit's answer is lost, after or before the commit really happened. */
    private final class LosesTheAnswer implements TransactionRunner {
        private final boolean landed;
        private boolean lost;

        private LosesTheAnswer(boolean landed) {
            this.landed = landed;
        }

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            if (lost) {
                return transactions.inTransaction(work);
            }
            lost = true;
            if (landed) {
                transactions.inTransaction(work);
            }
            throw new CommitUnknownException("demo deadline exceeded", null);
        }
    }

    private record Note(UUID id, long version) implements Versioned {
        private static Change<Note> create() {
            return at(new Note(UUID.randomUUID(), 0), "note.created");
        }

        private Change<Note> edited() {
            return at(new Note(id, version + 1), "note.edited");
        }

        private Change<Note> deleted() {
            return at(new Note(id, version + 1), "note.deleted");
        }

        private static Change<Note> at(Note note, String type) {
            return new Change<>(note, List.of(new NoteEvent(UUID.randomUUID(), type, note.id(), note.version(), Fixtures.CLOCK.instant())));
        }
    }

    private record NoteEvent(UUID eventId, String type, UUID aggregateId, long aggregateVersion, Instant occurredAt)
            implements DomainEvent {
    }

    private final class NoteStore implements VersionedStore<Note>, TransactionalResource {
        private final Map<UUID, Note> rows = new HashMap<>();

        @Override
        public Note get(UUID id) {
            return rows.get(id);
        }

        @Override
        public void insert(Change<Note> change) {
            rows.put(change.state().id(), change.state());
            append(change);
        }

        @Override
        public void update(Change<Note> change, long expectedVersion) {
            requireVersion(change, expectedVersion);
            rows.put(change.state().id(), change.state());
            append(change);
        }

        private void requireVersion(Change<Note> change, long expectedVersion) {
            var actual = rows.get(change.state().id()).version();
            if (actual != expectedVersion) {
                throw new OptimisticLockException(change.state().id(), expectedVersion, actual);
            }
        }

        private void append(Change<Note> change) {
            change.events().forEach(event -> events.append(event, Commands.current()));
        }

        @Override
        public void shareLock(CommitLock lock) {
        }

        @Override
        public Object snapshot() {
            return Map.copyOf(rows);
        }

        @Override
        @SuppressWarnings("unchecked")
        public void restore(Object snapshot) {
            rows.clear();
            rows.putAll((Map<UUID, Note>) snapshot);
        }
    }
}
