package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.PaymentActivity;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.OutboxRelay;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the delivery rules: parallel across payments, ordered within one, shared between instances. */
class OutboxRelayTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());
    private static final CommandContext COMMAND = new CommandContext(
            UUID.randomUUID(), "DemoCommand", new Principal.SystemJob("test"), "demo-trace", null);

    private final TestClock clock = new TestClock();
    private final InMemoryOutbox outbox = new InMemoryOutbox(clock);

    @Test
    void differentPaymentsAreDeliveredAtTheSameTime() {
        var together = new CyclicBarrier(8);
        IntStream.range(0, 8).forEach(index -> append(UUID.randomUUID(), "only"));

        // Every delivery waits for the other seven, so delivering one by one would time out.
        var delivered = relay("worker", message -> await(together)).drain();

        assertEquals(8, delivered);
        assertTrue(outbox.unpublished().isEmpty());
    }

    @Test
    void onePaymentIsDeliveredInOrder() {
        var payment = UUID.randomUUID();
        var keys = IntStream.range(0, 40).mapToObj(index -> "step-" + index).toList();
        keys.forEach(key -> append(payment, key));
        var seen = new ConcurrentLinkedQueue<String>();

        relay("worker", message -> seen.add(key(message))).drain();

        assertEquals(keys, List.copyOf(seen));
    }

    @Test
    void aFailureHoldsBackItsOwnPaymentOnlyAndIsRetriedLater() {
        var stuck = UUID.randomUUID();
        append(stuck, "stuck-1");
        append(stuck, "stuck-2");
        append(UUID.randomUUID(), "fine");
        var seen = new ConcurrentLinkedQueue<String>();
        var ledgerDown = new boolean[] {true};
        var relay = relay("worker", message -> {
            if (ledgerDown[0] && key(message).equals("stuck-1")) {
                throw new IllegalStateException("demo ledger down");
            }
            seen.add(key(message));
        });

        assertEquals(1, relay.drain());
        assertEquals(List.of("fine"), List.copyOf(seen));
        ledgerDown[0] = false;
        assertEquals(0, relay.drain(), "it was retried without waiting");

        clock.advance(Duration.ofMinutes(1));
        assertEquals(2, relay.drain());
        assertEquals(List.of("fine", "stuck-1", "stuck-2"), List.copyOf(seen));
    }

    @Test
    void theWaitGrowsWithEachFailure() {
        append(UUID.randomUUID(), "stuck");
        var tries = new AtomicInteger();
        var relay = relay("worker", message -> {
            tries.incrementAndGet();
            throw new IllegalStateException("demo ledger down");
        });
        for (var second = 0; second < 60; second++) {
            relay.drain();
            clock.advance(Duration.ofSeconds(1));
        }

        assertTrue(tries.get() >= 4 && tries.get() <= 8, "tried " + tries.get() + " times in a minute");
        assertEquals(1, outbox.unpublished().size());
    }

    @Test
    void instancesShareTheWorkWithoutRepeatingIt() throws Exception {
        IntStream.range(0, 300).forEach(index -> append(UUID.randomUUID(), "key-" + index));
        var deliveries = new ConcurrentHashMap<String, Integer>();
        Consumer<OutboxMessage> count = message -> {
            deliveries.merge(key(message), 1, Integer::sum);
            Thread.onSpinWait();
        };
        var threads = new ArrayList<Thread>();
        for (var instance = 0; instance < 4; instance++) {
            var relay = relay("worker-" + instance, count);
            threads.add(Thread.ofVirtual().start(relay::drain));
        }
        for (var thread : threads) {
            thread.join();
        }

        assertEquals(300, deliveries.size());
        assertTrue(deliveries.values().stream().allMatch(times -> times == 1), deliveries.toString());
    }

    @Test
    void anotherInstanceTakesOverWhenALeaseRunsOut() {
        var payment = UUID.randomUUID();
        append(payment, "orphan");
        var partition = outbox.unpublished().getFirst().partition();
        assertTrue(outbox.lease(partition, "dead-worker", Duration.ofSeconds(30)));
        var relay = relay("worker", message -> { });

        assertEquals(0, relay.drain());
        clock.advance(Duration.ofSeconds(31));
        assertEquals(1, relay.drain());
    }

    @Test
    void aSlowReadModelDoesNotHoldUpMoney() throws Exception {
        var payment = UUID.randomUUID();
        outbox.append(new OutboxIntent.Project(new PaymentActivity(
                payment, "OUTBOUND", Market.NG, "COMPLETED", AMOUNT, 1, clock.instant())), COMMAND);
        append(payment, "capture");
        var viewBlocked = new CountDownLatch(1);
        var captured = new CountDownLatch(1);
        var drain = Thread.ofVirtual().start(relay("worker", message -> {
            if (message.intent() instanceof OutboxIntent.Project) {
                await(viewBlocked);
            } else {
                captured.countDown();
            }
        })::drain);

        assertTrue(captured.await(5, TimeUnit.SECONDS));
        viewBlocked.countDown();
        drain.join();
    }

    @Test
    void aSlowDeliveryHoldsUpNoOtherPartition() throws Exception {
        append(UUID.randomUUID(), "slow");
        var slow = new CountDownLatch(1);
        var others = new CountDownLatch(20);
        try (var relay = relay("worker", message -> {
            if (key(message).equals("slow")) {
                await(slow);
            } else {
                others.countDown();
            }
        })) {
            relay.start();
            var slowPartition = outbox.unpublished().getFirst().partition();
            Stream.generate(UUID::randomUUID).filter(id -> OutboxPort.partitionOf("money:" + id) != slowPartition).limit(20)
                    .forEach(id -> append(id, "fast"));

            relay.start();

            assertTrue(others.await(3, TimeUnit.SECONDS), others.getCount() + " wait for the slow one");
            slow.countDown();
        }
        assertEquals(0, outbox.backlog().messages(), "closing waits for what has begun");
    }

    /** Merchants have minutes to accept a payment. A ledger that is slow for an hour must not use them up. */
    @Test
    void aSlowLedgerDoesNotKeepOtherMessagesWaiting() throws Exception {
        assertOvertakes(index -> new OutboxIntent.CaptureHold(UUID.randomUUID(), AMOUNT, null, "slow-" + index), askTerminal());
    }

    @Test
    void aSlowTerminalOrViewDoesNotKeepMoneyWaiting() throws Exception {
        assertOvertakes(index -> askTerminal(), new OutboxIntent.CaptureHold(UUID.randomUUID(), AMOUNT, null, "urgent"));
    }

    private static OutboxIntent askTerminal() {
        return new OutboxIntent.AcceptanceRequested(UUID.randomUUID(), "demo-terminal", AMOUNT, Instant.EPOCH);
    }

    /** Enough of the slow kind to fill every partition and every delivery. */
    private void assertOvertakes(IntFunction<OutboxIntent> slowOnes, OutboxIntent urgent) throws Exception {
        var release = new CountDownLatch(1);
        var arrived = new CountDownLatch(1);
        IntStream.range(0, 1_280).forEach(index -> outbox.append(slowOnes.apply(index), COMMAND));
        try (var relay = relay("worker", message -> {
            if (message.intent().equals(urgent)) {
                arrived.countDown();
            } else {
                await(release);
            }
        })) {
            relay.start();
            Thread.sleep(200);
            outbox.append(urgent, COMMAND);
            relay.start();

            assertTrue(arrived.await(3, TimeUnit.SECONDS), "it waits behind messages that have nothing to do with it");
            release.countDown();
        } finally {
            release.countDown();
        }
    }

    @Test
    void aLeaseIsRenewedWhileADeliveryRuns() throws Exception {
        var realTime = new InMemoryOutbox(Clock.systemUTC());
        realTime.append(new OutboxIntent.CaptureHold(UUID.randomUUID(), AMOUNT, null, "slow"), COMMAND);
        var begun = new CountDownLatch(1);
        var slow = new CountDownLatch(1);
        var deliveries = new AtomicInteger();
        Consumer<OutboxMessage> delivery = message -> {
            deliveries.incrementAndGet();
            begun.countDown();
            await(slow);
        };
        var lease = Duration.ofMillis(300);
        try (var owner = new OutboxRelay(realTime, delivery, Clock.systemUTC(), "owner", 4, lease);
             var other = new OutboxRelay(realTime, delivery, Clock.systemUTC(), "other", 4, lease)) {
            owner.start();
            await(begun);
            Thread.sleep(900);

            assertEquals(0, other.drain());
            slow.countDown();
        }
        assertEquals(1, deliveries.get());
    }

    @Test
    void aWorkerThatLostItsLeaseStopsBeforeTheNextMessage() {
        var payment = UUID.randomUUID();
        IntStream.range(0, 5).forEach(index -> append(payment, "step-" + index));
        var losing = (OutboxPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{OutboxPort.class}, new InvocationHandler() {
            private final AtomicInteger leases = new AtomicInteger();

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                return method.getName().equals("lease") && leases.incrementAndGet() > 1 ? false : method.invoke(outbox, args);
            }
        });
        var delivered = new AtomicInteger();
        try (var relay = new OutboxRelay(losing, message -> {
            delivered.incrementAndGet();
            LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
        }, clock, "worker", 4, Duration.ofMillis(300))) {
            relay.drain();
        }

        assertTrue(delivered.get() < 5, "delivered " + delivered.get());
    }

    /** A delivery may run a command, and commands ask for delivery when they are done. */
    @Test
    void aDeliveryThatAsksForDeliveryDoesNotWaitForItself() {
        var payment = UUID.randomUUID();
        append(payment, "first");
        var relay = new AtomicReference<OutboxRelay>();
        relay.set(relay("worker", message -> {
            if (key(message).equals("first")) {
                append(payment, "second");
                relay.get().drain();
            }
        }));

        assertEquals(2, assertTimeoutPreemptively(Duration.ofSeconds(5), relay.get()::drain));
    }

    @Test
    void closingDoesNotWaitForTheRestOfABatch() throws Exception {
        var payment = UUID.randomUUID();
        IntStream.range(0, 100).forEach(index -> append(payment, "step-" + index));
        var delivered = new AtomicInteger();
        var begun = new CountDownLatch(3);
        var relay = relay("worker", message -> {
            LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
            delivered.incrementAndGet();
            begun.countDown();
        });
        relay.start();
        await(begun);
        relay.close();

        assertTrue(delivered.get() < 20, "delivered " + delivered.get());
        assertEquals(100 - delivered.get(), outbox.unpublished().size(), "what was delivered is noted");
    }

    @Test
    void theBacklogShowsHowLongTheOldestMessageHasWaited() {
        append(UUID.randomUUID(), "waiting");
        clock.advance(Duration.ofMinutes(3));
        append(UUID.randomUUID(), "new");

        var backlog = outbox.backlog();
        assertEquals(2, backlog.messages());
        assertEquals(Duration.ofMinutes(3), backlog.oldest());
    }

    @Test
    void aConfirmCanLeaveDeliveryToTheWorkers() {
        ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip").scriptSubmit(new ProviderOutcome.Succeeded("demo-ref"));
        var platform = PaymentsComposition.builder()
                .clock(clock)
                .deliverInBackground()
                .provider(nip)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        var transfer = platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey("demo-background"), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(0, platform.ledger().invocationCount(LedgerKeys.post(transfer.id())));

        assertTrue(platform.workers().relayOutbox() > 0);
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(transfer.id())));
    }

    private OutboxRelay relay(String owner, Consumer<OutboxMessage> delivery) {
        return new OutboxRelay(outbox, delivery, clock, owner, 64);
    }

    private void append(UUID payment, String key) {
        outbox.append(new OutboxIntent.CaptureHold(payment, AMOUNT, null, key), COMMAND);
    }

    private static String key(OutboxMessage message) {
        return ((OutboxIntent.CaptureHold) message.intent()).key();
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }
}
