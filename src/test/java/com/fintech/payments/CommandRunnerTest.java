package com.fintech.payments;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.roles.MapReturnStrategies;
import com.fintech.payments.runtime.BoundedTerminals;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.runtime.GuardedCoreBanking;
import com.fintech.payments.runtime.OutsideCalls;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the command contract: decide first, commit everything once, and on a version
 * conflict decide again from current state with nothing left over from the lost attempt.
 */
class CommandRunnerTest {
    private static final Instant NOW = Fixtures.CLOCK.instant();
    private static final Caller CALLER = new Caller(new Principal.SystemJob("test"), "demo-trace", null);

    private final InMemoryOutbox outbox = new InMemoryOutbox();
    private final InMemoryEventLog events = new InMemoryEventLog();
    private final InMemoryTransferRepository transfers = new InMemoryTransferRepository(events);
    private final InMemoryCommandLog log = new InMemoryCommandLog();
    private final InMemoryTransactionRunner transactions = new InMemoryTransactionRunner(transfers, events, outbox, log);
    private final Commands commands = new Commands(
            new DomainRegistry().register(Transfer.class, transfers), transactions, outbox, log, List.of());

    @Test
    void decidesOutsideTheTransactionAndCommitsOnce() {
        var stored = run((caller, id, uow) -> {
            assertFalse(transactions.inTransaction());
            return uow.save(receive("demo-one"));
        }, null);

        assertEquals(stored, transfers.get(stored.id()));
        assertEquals(1, transactions.commits());
    }

    @Test
    void savingAModelTwiceStoresTheLastStateAndEveryEvent() {
        var stored = run((caller, id, uow) -> {
            var received = uow.save(receive("demo-twice"));
            return uow.save(received.validate(NOW));
        }, null);

        assertEquals(TransferState.VALIDATED, transfers.get(stored.id()).state());
        assertEquals(List.of("transfer.received", "transfer.validated"), eventTypes());
        assertEquals(1, transactions.commits());
    }

    @Test
    void conflictReloadsAndLeavesNothingFromTheLostAttempt() {
        var id = stored("demo-conflict");
        var attempts = new AtomicInteger();
        var result = run((caller, ignored, uow) -> {
            var current = transfers.get(id);
            uow.enqueue(new OutboxIntent.CaptureHold(id, new Money(100, Market.NG.currency()), null, "demo-key"));
            if (attempts.incrementAndGet() == 1) {
                competingWrite(current.validate(NOW), current.version());
                return uow.save(current.validate(NOW));
            }
            return uow.save(current.reserveFunds(NOW));
        }, null);

        assertEquals(2, attempts.get());
        assertEquals(TransferState.FUNDS_RESERVED, result.state());
        assertEquals(1, outbox.all().stream().filter(message -> message.intent() instanceof OutboxIntent.CaptureHold).count());
    }

    @Test
    void everyAttemptHasItsOwnCommandId() {
        var id = stored("demo-ids");
        Set<UUID> ids = new HashSet<>();
        run((caller, ignored, uow) -> {
            ids.add(Commands.current().commandId());
            var current = transfers.get(id);
            if (ids.size() == 1) {
                competingWrite(current.validate(NOW), current.version());
                return uow.save(current.validate(NOW));
            }
            return current;
        }, null);

        assertEquals(2, ids.size());
    }

    @Test
    void givesUpAfterThreeConflicts() {
        var id = stored("demo-stubborn");
        var stale = transfers.get(id);
        competingWrite(stale.validate(NOW), stale.version());
        var attempts = new AtomicInteger();

        assertThrows(OptimisticLockException.class, () -> run((caller, ignored, uow) -> {
            attempts.incrementAndGet();
            return uow.save(stale.validate(NOW));
        }, null));
        assertEquals(3, attempts.get());
    }

    @Test
    void otherFailuresAreNotRetriedAndStoreNothing() {
        var attempts = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> run((caller, ignored, uow) -> {
            attempts.incrementAndGet();
            uow.save(receive("demo-failed"));
            throw new IllegalStateException("demo rule broken");
        }, null));

        assertEquals(1, attempts.get());
        assertTrue(transfers.all().isEmpty());
        assertTrue(outbox.all().isEmpty());
    }

    @Test
    void ledgerCallInsideACommandIsRefused() {
        var bank = new InMemoryCoreBanking();
        var ledger = new GuardedCoreBanking(bank, OutsideCalls.UNWATCHED);

        assertThrows(IllegalStateException.class, () -> run((caller, ignored, uow) -> {
            ledger.reserveHold("demo-hold", UUID.randomUUID(), new Money(100, Market.NG.currency()), "demo-source");
            return null;
        }, null));
        assertTrue(bank.receipts().isEmpty());
    }

    @Test
    void askingATerminalInsideACommandIsRefused() {
        var asked = new AtomicInteger();
        var terminals = new BoundedTerminals((_, _, _, _) -> asked.incrementAndGet(), Duration.ofSeconds(5), 1, OutsideCalls.UNWATCHED);

        assertThrows(IllegalStateException.class, () -> run((caller, ignored, uow) -> {
            terminals.notifyAcceptanceRequested(UUID.randomUUID(), "demo-terminal", new Money(100, Market.NG.currency()), NOW);
            return null;
        }, null));
        assertEquals(0, asked.get());
    }

    /** A scheme cannot recognise a repeat, so a command that is tried again would pay twice. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sendingAReturnInsideACommandIsRefused(boolean repeatable) {
        var sent = new AtomicInteger();
        var strategies = new EnumMap<Market, ReturnStrategy>(Market.class);
        for (var market : Market.values()) {
            strategies.put(market, new CountingReturn(market, repeatable, sent));
        }
        var returns = new MapReturnStrategies(strategies, Duration.ofSeconds(5));

        assertThrows(IllegalStateException.class, () -> run((caller, ignored, uow) -> {
            returns.forMarket(Market.EG).execute(null);
            return null;
        }, null));
        assertEquals(0, sent.get());
        assertEquals(repeatable, returns.forMarket(Market.EG).repeatable());
    }

    private record CountingReturn(Market market, boolean repeatable, AtomicInteger sent) implements ReturnStrategy {
        @Override
        public ReturnResult execute(ReturnInstruction instruction) {
            sent.incrementAndGet();
            return new ReturnResult(null, null, null, new ProviderOutcome.Succeeded("demo-return"));
        }
    }

    @Test
    void aCommandCannotRunInsideAnother() {
        assertThrows(IllegalStateException.class, () -> run((caller, ignored, uow) ->
                run((innerCaller, alsoIgnored, inner) -> null, null), null));
    }

    @Test
    void commandKnowsWhoAskedAndItsEventsKeepIt() {
        var staff = new Caller(new Principal.Staff("demo-agent"), "demo-trace", UUID.randomUUID());
        commands.run(Command.<UUID, Transfer>named("DemoCommand", (caller, ignored, uow) -> {
            assertEquals(staff, caller);
            return uow.save(receive("demo-asked"));
        }), null, staff);

        var stored = events.recorded().getFirst().command();
        assertEquals(new Principal.Staff("demo-agent"), stored.principal());
        assertEquals(staff.correlationId(), stored.correlationId());
        assertEquals(staff.causationId(), stored.causationId());
    }

    @Test
    void anUnregisteredModelFailsWhenSavedNotAtCommit() {
        var unregistered = new Commands(new DomainRegistry(), transactions, outbox, log, List.of());

        assertThrows(IllegalStateException.class,
                () -> unregistered.run(Command.named("DemoCommand",
                        (caller, ignored, uow) -> uow.save(receive("demo-unmapped"))), null, CALLER));
        assertEquals(0, transactions.invocations());
    }

    @Test
    void aModelHasOneRepository() {
        var registry = new DomainRegistry().register(Transfer.class, transfers);

        assertThrows(IllegalStateException.class, () -> registry.register(Transfer.class, transfers));
    }

    private Transfer run(Command<UUID, Transfer> command, UUID params) {
        return commands.run(Command.named("DemoCommand", command), params, CALLER);
    }

    private UUID stored(String key) {
        return run((caller, ignored, uow) -> uow.save(receive(key)), null).id();
    }

    /** Another worker, so another thread: a command cannot start inside a command. */
    private void competingWrite(Change<Transfer> change, long expectedVersion) {
        try {
            Thread.ofVirtual().start(() -> Fixtures.inCommand(
                    () -> transactions.inTransaction(() -> transfers.update(change, expectedVersion)))).join();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    private List<String> eventTypes() {
        return events.all().stream().map(DomainEvent::type).toList();
    }

    private static Change<Transfer> receive(String key) {
        return Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey(key), Market.NG, "API",
                TransferProfile.CUSTOMER, new Money(250_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "demo-source-ng",
                Fixtures.stamp(Market.NG), NOW);
    }
}
