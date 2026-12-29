package com.fintech.payments;

import com.fintech.payments.bootstrap.SchedulerRoleConfiguration;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.BoundedTerminals;
import com.fintech.payments.runtime.BulkheadRejectedException;
import com.fintech.payments.runtime.OutsideCalls;
import com.fintech.payments.runtime.ProviderTimeoutException;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Something we ask before a payment goes on answers nobody. The payments that do not need it are recovered as usual. */
class SlowDependencyTest {
    /** Many times what one recovery job works on at once, because the store here has no order. */
    private static final int WAITING = 640;

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final Screening screening = new Screening();
    private final Directory directory = new Directory();
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock).interceptor(crash).screening(screening).directory(directory).provider(nip).inboundProvider(new NgPosInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @Test
    void transfersThatWaitForScreeningDoNotHoldUpTheOthers() throws Exception {
        screening.away = true;
        for (var index = 0; index < WAITING; index++) {
            var key = "demo-waiting-" + index;
            assertThrows(IllegalStateException.class, () -> pay(key));
        }
        screening.away = false;
        crash.after("ReserveFunds");
        assertThrows(CrashAfter.Crash.class, () -> pay("demo-held"));
        var held = platform.transfers().all().stream()
                .filter(transfer -> transfer.state() == TransferState.FUNDS_RESERVED).findFirst().orElseThrow().id();
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));

        whileItHangs(screening.answers, () -> platform.scheduler().resumeStuckTransfers(),
                () -> platform.transfers().get(held).state() == TransferState.COMPLETED);
    }

    @Test
    void creditsWithoutAnAccountDoNotHoldUpAReturn() throws Exception {
        for (var index = 0; index < WAITING; index++) {
            assertEquals(IncomingCreditState.RECEIVED, receive("nobody", "demo-waiting-" + index).state());
        }
        var credit = receive("terminal", "demo-unaccepted");
        clock.advance(Duration.ofHours(1));
        crash.after("BeginReturn");
        assertThrows(CrashAfter.Crash.class,
                () -> platform.scheduler().fireAcceptanceTimeout(credit.id(), credit.version(), clock.instant()));
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-returned"));

        whileItHangs(directory.answers, () -> platform.scheduler().resumeStuckCredits(),
                () -> platform.credits().get(credit.id()).state() == IncomingCreditState.RETURNED);
    }

    /** Telling a terminal is a courtesy. Money that has nothing to do with it must still reach the ledger. */
    @Test
    void aTerminalThatHangsDoesNotKeepPostingsFromTheLedger() throws Exception {
        var silent = new CountDownLatch(1);
        var shop = PaymentsComposition.builder()
                .clock(clock).provider(nip).inboundProvider(new NgPosInboundAdapter()).deliverInBackground().lookupTimeout(Duration.ofMillis(200))
                .terminals((_, _, _, _) -> await(new AtomicReference<>(silent)))
                .account(Market.NG, "terminal", new ResolvedAccount("demo", "demo-merchant",
                        new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-settlement")))
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        try {
            for (var index = 0; index < WAITING; index++) {
                shop.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "demo-pos-" + index,
                        new Money(1_000, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                        "terminal", Fixtures.stamp(Market.NG), clock.instant()));
            }
            shop.workers().startRelay();
            Thread.sleep(300);
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
            var paid = pay(shop, "demo-paid").id();

            await(() -> {
                shop.workers().startRelay();
                return shop.ledger().applied(LedgerKeys.post(paid));
            });
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> shop.workers().close(), "it cannot shut down");
        } finally {
            silent.countDown();
        }
    }

    /** The money has gone back to the payer by then, so nobody may be asked to take it. */
    @Test
    void aTerminalIsNotAskedAfterTheDeadline() {
        var asked = new AtomicInteger();
        var shop = PaymentsComposition.builder()
                .clock(clock).provider(nip).inboundProvider(new NgPosInboundAdapter()).deliverInBackground()
                .terminals((_, _, _, _) -> {
                    asked.incrementAndGet();
                    throw new IllegalStateException("switched off");
                })
                .account(Market.NG, "terminal", new ResolvedAccount("demo", "demo-merchant",
                        new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-settlement")))
                .build();
        shop.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "demo-off",
                new Money(1_000, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "terminal", Fixtures.stamp(Market.NG), clock.instant()));
        shop.workers().relayOutbox();
        assertEquals(1, asked.get());

        clock.advance(Duration.ofMinutes(15));
        shop.workers().relayOutbox();

        assertEquals(1, asked.get());
        assertEquals(0, shop.workers().backlog().messages(), "it is not tried for ever");
    }

    /** Some clients do not react to an interrupt. Each retry would add another call that never ends. */
    @Test
    void aTerminalCallKeepsItsRoomUntilItHasReallyEnded() throws Exception {
        var entered = new Semaphore(0);
        var free = new CountDownLatch(1);
        var terminals = new BoundedTerminals((_, _, _, _) -> {
            entered.release();
            while (free.getCount() > 0) {
                Thread.interrupted();
                Thread.onSpinWait();
            }
        }, Duration.ofMillis(50), 1, OutsideCalls.UNWATCHED);
        try {
            assertThrows(ProviderTimeoutException.class, () -> ask(terminals));
            assertThrows(BulkheadRejectedException.class, () -> ask(terminals));
            assertEquals(1, entered.availablePermits());
        } finally {
            free.countDown();
        }
    }

    private void ask(BoundedTerminals terminals) {
        terminals.notifyAcceptanceRequested(UUID.randomUUID(), "demo", new Money(1, Market.NG.currency()), clock.instant());
    }

    /** The pass that hangs has been running for a while. What gets stuck now must not wait for its end. */
    @Test
    void aTransferThatGetsStuckDuringASlowPassIsRecovered() throws Exception {
        screening.away = true;
        for (var index = 0; index < WAITING; index++) {
            var key = "demo-waiting-" + index;
            assertThrows(IllegalStateException.class, () -> pay(key));
        }
        screening.away = false;
        clock.advance(Duration.ofMinutes(5));
        var silent = new CountDownLatch(1);
        screening.answers.set(silent);
        var jobs = schedule().stream().map(job -> Thread.ofVirtual().start(() -> repeat(job))).toList();
        try {
            assertTrue(screening.asked.tryAcquire(32, 5, TimeUnit.SECONDS), "the slow pass has begun");
            Thread.sleep(200); // and has looked at every other state
            screening.answers.set(new CountDownLatch(0));
            crash.after("ReserveFunds");
            assertThrows(CrashAfter.Crash.class, () -> pay("demo-held"));
            var held = platform.transfers().all().stream()
                    .filter(transfer -> transfer.state() == TransferState.FUNDS_RESERVED).findFirst().orElseThrow().id();
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
            clock.advance(Duration.ofMinutes(5));

            await(() -> platform.transfers().get(held).state() == TransferState.COMPLETED);
        } finally {
            silent.countDown();
            jobs.forEach(Thread::interrupt);
            for (var job : jobs) {
                job.join();
            }
        }
    }

    private List<Runnable> schedule() {
        var jobs = new ScheduledTaskRegistrar();
        new SchedulerRoleConfiguration(platform.scheduler(), null, new SimpleMeterRegistry()).configureTasks(jobs);
        return jobs.getFixedDelayTaskList().stream().map(IntervalTask::getRunnable).toList();
    }

    /** Like Spring with a fixed delay: again some time after it has ended. */
    private static void repeat(Runnable job) {
        while (!Thread.currentThread().isInterrupted()) {
            job.run();
            try {
                Thread.sleep(20);
            } catch (InterruptedException over) {
                return;
            }
        }
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        var until = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!done.getAsBoolean() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean(), "it waits behind payments that have nothing to do with it");
    }

    private void whileItHangs(AtomicReference<CountDownLatch> answers, Runnable job, BooleanSupplier done) throws InterruptedException {
        clock.advance(Duration.ofMinutes(5));
        answers.set(new CountDownLatch(1));
        var pass = Thread.ofVirtual().start(job);
        try {
            await(done);
        } finally {
            answers.get().countDown();
            pass.join();
        }
    }

    private void pay(String key) {
        pay(platform, key);
    }

    private static Transfer pay(PaymentsComposition platform, String key) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, "demo-source", Market.NG));
    }

    private IncomingCredit receive(String account, String reference) {
        return platform.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD,
                reference, new Money(1_000, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887"),
                account, Fixtures.stamp(Market.NG), clock.instant()));
    }

    private static void await(AtomicReference<CountDownLatch> answers) {
        try {
            answers.get().await();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    private static final class Screening extends InMemoryScreening {
        private final AtomicReference<CountDownLatch> answers = new AtomicReference<>(new CountDownLatch(0));
        private final Semaphore asked = new Semaphore(0);
        private volatile boolean away;

        @Override
        public ScreeningAdvice screenOutbound(UUID transferId, Money amount, Market market) {
            if (away) {
                throw new IllegalStateException("screening is away");
            }
            asked.release();
            await(answers);
            return super.screenOutbound(transferId, amount, market);
        }
    }

    /** Knows the terminal of one merchant. */
    private static final class Directory implements VirtualAccountDirectoryPort {
        private final AtomicReference<CountDownLatch> answers = new AtomicReference<>(new CountDownLatch(0));

        @Override
        public Optional<ResolvedAccount> resolve(Market market, String accountRef) {
            await(answers);
            return accountRef.equals("terminal")
                    ? Optional.of(new ResolvedAccount("demo", "demo-merchant",
                            new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-settlement")))
                    : Optional.empty();
        }

        @Override
        public Optional<ResolvedAccount> resolve(Destination recipient) {
            return Optional.empty();
        }
    }
}
