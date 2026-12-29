package com.fintech.payments;

import com.fintech.payments.bootstrap.SchedulerRoleConfiguration;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferEvent;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.BulkheadRejectedException;
import com.fintech.payments.runtime.CommandCall;
import com.fintech.payments.runtime.CommandInterceptor;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins that background work stays cheap, and that trouble in one payment or provider does not spread. */
class ScheduledWorkTest {
    private final TestClock clock = new TestClock();
    private final Provider provider = new Provider();
    private final FailOnce failOnce = new FailOnce();
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(provider)
            .inboundProvider(new NgPosInboundAdapter())
            .interceptor(failOnce)
            .bulkhead(4, Duration.ofMillis(200))
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, "demo-terminal", new ResolvedAccount("demo-terminal", "demo-merchant",
                    new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-merchant")))
            .build();

    @Test
    void aPaymentThatStaysPendingIsCheckedLessAndLessOften() {
        var transfer = confirm("demo-slow-bank");

        checkEveryFiveSeconds(Duration.ofMinutes(1));
        var early = provider.statusQueries.get();
        assertTrue(early >= 3, "a fresh payment is checked soon: " + early);

        checkEveryFiveSeconds(Duration.ofHours(24));
        assertTrue(provider.statusQueries.get() < 80, "checks in a day: " + provider.statusQueries.get());
        assertEquals(TransferState.PENDING, stored(transfer).state());
        assertEquals(1, platform.events().all().stream().filter(TransferEvent.AttemptAccepted.class::isInstance).count(),
                "the same answer again is not news");

        provider.status = new ProviderOutcome.Succeeded("demo-done");
        checkEveryFiveSeconds(Duration.ofMinutes(31));
        assertEquals(TransferState.COMPLETED, stored(transfer).state());
    }

    @Test
    void anUnknownPaymentIsCheckedLessAndLessOftenToo() {
        provider.submit = new ProviderOutcome.Unknown("TIMEOUT");
        provider.status = new ProviderOutcome.Unknown("STILL_NOT_SURE");
        confirm("demo-unknown");

        checkEveryFiveSeconds(Duration.ofHours(24));

        assertTrue(provider.statusQueries.get() < 80, "checks in a day: " + provider.statusQueries.get());
    }

    @Test
    void aBacklogLargerThanTheLimitIsWorkedThrough() {
        for (var index = 0; index < 100; index++) {
            confirm("demo-backlog-" + index);
        }
        provider.status = new ProviderOutcome.Succeeded("demo-done");
        clock.advance(Duration.ofMinutes(1));

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> platform.scheduler().runStatusChecks(clock.instant()));

        assertTrue(platform.transfers().all().stream().allMatch(transfer -> transfer.state() == TransferState.COMPLETED));
    }

    /** It answers all the time, only not as fast as the questions come. No payment may be passed over for that. */
    @Test
    void aSlowProviderIsAskedAboutEveryPayment() {
        for (var index = 0; index < 30; index++) {
            confirm("demo-slow-answer-" + index);
        }
        provider.status = new ProviderOutcome.Succeeded("demo-done");
        provider.takes = Duration.ofMillis(60);
        clock.advance(Duration.ofMinutes(1));

        platform.scheduler().runStatusChecks(clock.instant());

        assertEquals(30, provider.statusQueries.get());
        assertTrue(platform.transfers().all().stream().allMatch(transfer -> transfer.state() == TransferState.COMPLETED));
    }

    /** Recovery asks the same provider and may hold its only slot for a while. */
    @Test
    void statusChecksWaitForASlotThatIsTakenAndSkipNoPayment() throws Exception {
        for (var index = 0; index < 10; index++) {
            confirm("demo-taken-" + index);
        }
        var held = new CountDownLatch(1);
        var free = new CountDownLatch(1);
        var recovery = Thread.ofVirtual().start(() -> platform.bulkhead().query(provider.providerCode(), () -> {
            held.countDown();
            try {
                return free.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
        }));
        assertTrue(held.await(5, TimeUnit.SECONDS));
        assertThrows(BulkheadRejectedException.class, () -> platform.bulkhead().query(provider.providerCode(), () -> "waited in vain"));
        clock.advance(Duration.ofMinutes(1));

        var checks = Thread.ofVirtual().start(() -> platform.scheduler().runStatusChecks(clock.instant()));
        Thread.sleep(300);
        free.countDown();
        recovery.join();
        checks.join();

        assertEquals(10, provider.statusQueries.get());
        assertEquals(0, platform.bulkhead().refused(), "that counts payments that failed, and pages somebody");
    }

    @Test
    void aProviderThatHangsDoesNotDelayTheQuestionsToAnother() throws Exception {
        var healthy = new Provider("demo-ng-other");
        var both = PaymentsComposition.builder().clock(clock).provider(provider).provider(healthy).bulkhead(4, Duration.ofMillis(200))
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                        Fixtures.candidate(healthy.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 10)))
                .build();
        confirm(both, "demo-hangs");
        provider.stuck = new CountDownLatch(1);
        var job = new SchedulerRoleConfiguration(both.scheduler(), null, new SimpleMeterRegistry());
        var running = Thread.ofVirtual().start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                job.runStatusChecks();
                Thread.yield();
            }
        });
        try {
            assertTrue(provider.asked.await(5, TimeUnit.SECONDS));
            provider.submit = new ProviderOutcome.Failed(false, "DECLINED");
            confirm(both, "demo-elsewhere");

            assertTrue(healthy.asked.await(3, TimeUnit.SECONDS), "it waits for a provider that has nothing to do with it");
        } finally {
            running.interrupt();
            provider.stuck.countDown();
            running.join();
        }
    }

    @Test
    void aCrashAfterARefusalIsPickedUpByTheNextCheck() {
        var transfer = confirm("demo-refused-later");
        provider.status = new ProviderOutcome.Failed(false, "DECLINED");
        failOnce.command = "FailTransfer";
        clock.advance(Duration.ofSeconds(6));
        platform.scheduler().runStatusChecks(clock.instant());
        assertEquals(TransferState.PENDING, stored(transfer).state());

        platform.scheduler().runStatusChecks(clock.instant());

        assertEquals(TransferState.FUNDS_RELEASED, stored(transfer).state());
    }

    @Test
    void statusChecksCannotUseUpTheSlotsForNewPayments() throws Exception {
        for (var index = 0; index < 4; index++) {
            confirm("demo-waiting-" + index);
        }
        provider.stuck = new CountDownLatch(1);
        clock.advance(Duration.ofMinutes(1));
        var checks = Thread.ofVirtual().start(() -> platform.scheduler().runStatusChecks(clock.instant()));
        assertTrue(provider.asked.await(5, TimeUnit.SECONDS));

        provider.submit = new ProviderOutcome.Succeeded("demo-paid");
        var transfer = confirm("demo-new-customer");
        provider.stuck.countDown();
        checks.join();

        assertEquals(TransferState.COMPLETED, transfer.state());
    }

    /** The deadline holds even if no scheduler has come by to enforce it. */
    @Test
    void aMerchantCannotAcceptAfterTheDeadline() {
        provider.submit = new ProviderOutcome.Succeeded("demo-returned");
        var credit = receive("demo-late");
        clock.advance(Duration.ofMinutes(15));

        assertInstanceOf(DecisionResult.Unchanged.class, platform.api().accept(credit.id(), credit.version(), "demo-merchant"));

        platform.scheduler().expireAcceptances(clock.instant());
        assertEquals(IncomingCreditState.RETURNED, platform.credits().get(credit.id()).state());
    }

    @Test
    void oneFailedAcceptanceTimeoutDoesNotStopTheOthers() {
        provider.submit = new ProviderOutcome.Succeeded("demo-returned");
        var credits = new IncomingCredit[] {receive("demo-1"), receive("demo-2"), receive("demo-3")};
        clock.advance(Duration.ofHours(1));
        failOnce.command = "BeginReturn";

        platform.scheduler().expireAcceptances(clock.instant());

        var returned = 0;
        for (var credit : credits) {
            returned += platform.credits().get(credit.id()).state() == IncomingCreditState.RETURNED ? 1 : 0;
        }
        assertEquals(2, returned);
        platform.scheduler().expireAcceptances(clock.instant());
        assertEquals(3, provider.submits.get());
    }

    private void checkEveryFiveSeconds(Duration length) {
        for (var elapsed = Duration.ZERO; elapsed.compareTo(length) < 0; elapsed = elapsed.plusSeconds(5)) {
            clock.advance(Duration.ofSeconds(5));
            platform.scheduler().runStatusChecks(clock.instant());
        }
    }

    private Transfer stored(Transfer transfer) {
        return platform.transfers().get(transfer.id());
    }

    private Transfer confirm(String key) {
        return confirm(platform, key);
    }

    private static Transfer confirm(PaymentsComposition platform, String key) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
    }

    private IncomingCredit receive(String ref) {
        return platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, ref, new Money(75_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "demo-terminal", Fixtures.stamp(Market.NG), clock.instant()));
    }

    private static final class FailOnce implements CommandInterceptor {
        private volatile String command = "";

        @Override
        public <R> R around(CommandCall call, Supplier<R> next) {
            synchronized (this) {
                if (call.context().name().equals(command)) {
                    command = "";
                    throw new IllegalStateException("demo failure");
                }
            }
            return next.get();
        }
    }

    private static final class Provider implements OutboundProviderPort {
        private final String code;
        private final AtomicInteger submits = new AtomicInteger();
        private final AtomicInteger statusQueries = new AtomicInteger();
        private final CountDownLatch asked = new CountDownLatch(1);
        private volatile ProviderOutcome submit = new ProviderOutcome.Accepted("demo-ack");
        private volatile ProviderOutcome status = new ProviderOutcome.Accepted("demo-ack");
        private volatile CountDownLatch stuck = new CountDownLatch(0);
        private volatile Duration takes = Duration.ZERO;

        private Provider() {
            this("demo-ng-nip");
        }

        private Provider(String code) {
            this.code = code;
        }

        @Override
        public String providerCode() {
            return code;
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            submits.incrementAndGet();
            return submit;
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            statusQueries.incrementAndGet();
            asked.countDown();
            try {
                assertTrue(stuck.await(10, TimeUnit.SECONDS));
                Thread.sleep(takes);
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
            return status;
        }
    }
}
