package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.command.FailTransfer;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins what happens when the process dies between two commits, and when two requests
 * race: the flow continues from the saved state, and money is sent at most once.
 */
class TransferFlowRecoveryTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());

    private final MovingClock clock = new MovingClock();
    private final FlakyScreening screening = new FlakyScreening();
    private final CrashingProvider provider = new CrashingProvider();
    private final PaymentsComposition platform = platform(provider);

    @Test
    void crashBeforeTheHoldResumesAndCompletes() {
        screening.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-1"));
        var stuck = only();
        assertEquals(TransferState.VALIDATED, stuck.state());
        assertFalse(platform.ledger().applied(LedgerKeys.hold(stuck.id())));

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(TransferState.COMPLETED, only().state());
        assertEquals(1, provider.submits.get());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(stuck.id())));
    }

    @Test
    void crashAfterTheHoldKeepsTheEarlierScreeningDecision() {
        screening.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-2"));
        var stuck = only();
        platform.ledger().reserveHold(LedgerKeys.hold(stuck.id()), stuck.id(), stuck.amount(), stuck.sourceAccountId());
        screening.advice = ScreeningAdvice.BLOCK;

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(TransferState.COMPLETED, only().state());
    }

    @Test
    void crashDuringTheProviderCallAsksForTheStatusAndNeverResends() {
        provider.crashNext = true;
        provider.status = new ProviderOutcome.Succeeded("demo-found");
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-3"));
        assertEquals(TransferState.SUBMITTED, only().state());

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(TransferState.COMPLETED, only().state());
        assertEquals(1, provider.submits.get());
        assertEquals(1, provider.statusQueries.get());
    }

    @Test
    void aSendThatMayStillBeRunningIsLeftAlone() {
        provider.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-4"));

        clock.advance(Duration.ofSeconds(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(TransferState.SUBMITTED, only().state());
        assertEquals(0, provider.statusQueries.get());
    }

    /** It was idle when the scheduler listed it, and somebody has moved it since. */
    @Test
    void aTransferThatMovedSinceItWasListedIsLeftAlone() {
        provider.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-moved"));

        clock.advance(Duration.ofSeconds(5));
        platform.outbound().recover(only().id(), new Caller(new Principal.SystemJob("test"), "demo-trace", null));

        assertEquals(TransferState.SUBMITTED, only().state());
        assertEquals(0, provider.statusQueries.get());
    }

    /** Two workers saw the same failure. One has tried the next provider since, and that failed too. */
    @Test
    void aWorkerThatSawFewerAttemptsDoesNotGiveUpForTheOther() {
        var store = new InMemoryTransferRepository(new InMemoryEventLog());
        var change = StateRulesTest.declinedTwice();
        var transfer = change.state();
        Fixtures.inCommand(() -> store.insert(change));
        var commands = new Commands(new DomainRegistry().register(Transfer.class, store), new InMemoryTransactionRunner(),
                new InMemoryOutbox(), new InMemoryCommandLog(), List.of());
        var caller = new Caller(new Principal.SystemJob("test"), "demo-trace", null);
        var giveUp = new FailTransfer(store, clock);

        assertEquals(transfer, commands.run(giveUp, new FailTransfer.Params(transfer.id(), 1, "DECLINED"), caller));
        assertEquals(TransferState.FAILED, commands.run(giveUp, new FailTransfer.Params(transfer.id(), 2, "DECLINED"), caller).state());
    }

    @Test
    void oneFailingRecoveryDoesNotBlockTheOthers() {
        provider.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-5"));
        provider.crashNext = true;
        assertThrows(DemoCrash.class, () -> confirm("demo-crash-6"));
        provider.status = new ProviderOutcome.Succeeded("demo-found");
        provider.failNextStatus.set(true);

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(1, platform.transfers().all().stream().filter(it -> it.state() == TransferState.COMPLETED).count());
        assertEquals(1, platform.transfers().all().stream().filter(it -> it.state() == TransferState.UNKNOWN).count(), "asked again later");
    }

    @Test
    void twoWorkersRecoveringOneTransferSendOnce() throws Exception {
        for (var round = 0; round < 50; round++) {
            var key = "demo-workers-" + round;
            screening.crashNext = true;
            assertThrows(DemoCrash.class, () -> confirm(key));
            clock.advance(Duration.ofMinutes(5));
            Callable<Transfer> worker = () -> {
                platform.scheduler().resumeStuckTransfers();
                return null;
            };
            race(worker, worker);
            assertEquals(round + 1, provider.submits.get());
        }
        assertTrue(platform.transfers().all().stream().allMatch(it -> it.state() == TransferState.COMPLETED));
    }

    @Test
    void aWorkerOvertakenWhileStartingItsAttemptDoesNotSend() {
        // Another worker completes the payment after this one has decided to send but before it commits.
        clock.duringStartAttempt = () -> {
            clock.advance(Duration.ofMinutes(5));
            assertDoesNotThrow(() -> Thread.ofVirtual().start(() -> platform.scheduler().resumeStuckTransfers()).join());
        };

        var transfer = confirm("demo-overtaken");

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(1, transfer.attempts().size());
        assertEquals(1, provider.submits.get());
    }

    @Test
    void replayBeforeTheHoldLeavesTheWorkToTheFirstRequest() {
        screening.crashNext = true;
        var intent = prepare();
        assertThrows(DemoCrash.class, () -> confirm(intent, "demo-early-replay"));

        assertEquals(TransferState.VALIDATED, confirm(intent, "demo-early-replay").state());
        assertEquals(0, provider.submits.get());
    }

    @Test
    void replayWhileInFlightNeitherSendsNorAsks() {
        provider.crashNext = true;
        assertThrows(DemoCrash.class, () -> {
            var intent = prepare();
            confirm(intent, "demo-replay");
        });
        var inFlight = only();

        var replay = confirm(inFlight.paymentIntentId(), "demo-replay");

        assertEquals(inFlight.id(), replay.id());
        assertEquals(1, provider.submits.get());
        assertEquals(0, provider.statusQueries.get());
    }

    @Test
    void concurrentConfirmsWithOneKeySendOnce() throws Exception {
        for (var round = 0; round < 50; round++) {
            var key = "demo-race-" + round;
            var intent = prepare();
            var before = provider.submits.get();
            var results = race(() -> confirm(intent, key), () -> confirm(intent, key));
            assertEquals(results[0].id(), results[1].id());
            assertEquals(before + 1, provider.submits.get());
        }
    }

    @Test
    void oneQuoteCannotFundTwoTransfers() throws Exception {
        for (var round = 0; round < 50; round++) {
            var intent = prepare();
            var first = "demo-quote-a-" + round;
            var second = "demo-quote-b-" + round;
            var before = platform.transfers().all().size();
            assertThrows(ExecutionException.class, () -> race(() -> confirm(intent, first), () -> confirm(intent, second)));
            assertEquals(before + 1, platform.transfers().all().size());
        }
        assertEquals(50, provider.submits.get());
    }

    @Test
    void holdReachesTheLedgerBeforeTheTransferSaysReserved() {
        var transfer = confirm("demo-order");
        var reserved = platform.events().recorded().stream()
                .filter(recorded -> recorded.event().aggregateId().equals(transfer.id()))
                .filter(recorded -> recorded.event().type().equals("transfer.funds_reserved"))
                .findFirst().orElseThrow();

        assertEquals("ReserveFunds", reserved.command().name());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.outbox().all().stream()
                .noneMatch(message -> message.intent().getClass().getSimpleName().equals("ReserveHold")));
    }

    private Transfer only() {
        assertEquals(1, platform.transfers().all().size());
        return platform.transfers().all().getFirst();
    }

    private UUID prepare() {
        return platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG))).id();
    }

    private Transfer confirm(String key) {
        return confirm(prepare(), key);
    }

    private Transfer confirm(UUID intentId, String key) {
        return platform.api().confirm(new ConfirmCommand(intentId, "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
    }

    private static Transfer[] race(Callable<Transfer> left, Callable<Transfer> right) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                barrier.await();
                return left.call();
            });
            var second = executor.submit(() -> {
                barrier.await();
                return right.call();
            });
            return new Transfer[] {first.get(), second.get()};
        }
    }

    private PaymentsComposition platform(OutboundProviderPort port) {
        return PaymentsComposition.builder()
                .clock(clock)
                .screening(screening)
                .provider(port)
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(port.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
    }

    /** Stands in for the process dying: nothing in the flow may catch it. */
    private static final class DemoCrash extends Error {
    }

    private static final class FlakyScreening extends InMemoryScreening {
        private boolean crashNext;
        private ScreeningAdvice advice;

        @Override
        public ScreeningAdvice screenOutbound(UUID paymentId, Money amount, Market market) {
            if (crashNext) {
                crashNext = false;
                throw new DemoCrash();
            }
            return advice == null ? super.screenOutbound(paymentId, amount, market) : advice;
        }
    }

    private static final class CrashingProvider implements OutboundProviderPort {
        private final AtomicInteger submits = new AtomicInteger();
        private final AtomicInteger statusQueries = new AtomicInteger();
        private volatile boolean crashNext;
        private final AtomicBoolean failNextStatus = new AtomicBoolean();
        private volatile ProviderOutcome status = new ProviderOutcome.Unknown("DEMO_NO_STATUS");

        @Override
        public String providerCode() {
            return "demo-ng-nip";
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            submits.incrementAndGet();
            if (crashNext) {
                crashNext = false;
                throw new DemoCrash();
            }
            return new ProviderOutcome.Succeeded("demo-sent");
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            statusQueries.incrementAndGet();
            if (failNextStatus.getAndSet(false)) {
                throw new IllegalStateException("demo status endpoint down");
            }
            return status;
        }
    }

    private static final class MovingClock extends Clock {
        private volatile Instant now = Fixtures.CLOCK.instant();
        private volatile Runnable duringStartAttempt;

        private static boolean inStartAttempt() {
            try {
                return Commands.current().name().equals("StartAttempt");
            } catch (IllegalStateException noCommand) {
                return false;
            }
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            var hook = duringStartAttempt;
            if (hook != null && inStartAttempt()) {
                duringStartAttempt = null;
                hook.run();
            }
            return now;
        }
    }
}
