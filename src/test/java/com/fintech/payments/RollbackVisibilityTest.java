package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.store.InMemoryIncomingCreditRepository;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.InMemoryPaymentIntentRepository;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins what other threads see while a transaction rolls back: rows committed before it
 * stay readable throughout, and rows it added are gone afterwards. A gap here would let
 * a replayed confirm miss its idempotency key and pay twice.
 */
class RollbackVisibilityTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());
    private static final Destination PAYEE = new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223");
    private static final Instant NOW = Fixtures.CLOCK.instant();
    private static final int ROLLBACKS = 20_000;

    @Test
    void committedTransferStaysVisibleDuringRollback() throws Exception {
        var transfers = new InMemoryTransferRepository(new InMemoryEventLog());
        Fixtures.inCommand(() -> {
            transfers.insert(transfer("demo-kept"));
            return null;
        });

        assertAlwaysVisible(transfers,
                () -> transfers.findByIdempotency("demo-caller", new IdempotencyKey("demo-kept")).isPresent());
    }

    @Test
    void committedCreditStaysVisibleDuringRollback() throws Exception {
        var credits = new InMemoryIncomingCreditRepository(new InMemoryEventLog());
        Fixtures.inCommand(() -> credits.insert(credit("demo-kept")));

        assertAlwaysVisible(credits, () -> credits.findByIngress("demo-provider", "demo-kept").isPresent());
    }

    @Test
    void committedIntentStaysVisibleDuringRollback() throws Exception {
        var intents = new InMemoryPaymentIntentRepository(new InMemoryEventLog());
        var prepared = intent();
        var intent = prepared.state();
        Fixtures.inCommand(() -> {
            intents.insert(prepared);
            return null;
        });

        assertAlwaysVisible(intents, () -> intents.find(intent.id()).isPresent());
    }

    @Test
    void rollbackRemovesRowsAddedSinceTheSnapshot() {
        var credits = new InMemoryIncomingCreditRepository(new InMemoryEventLog());
        Fixtures.inCommand(() -> credits.insert(credit("demo-kept")));
        var snapshot = credits.snapshot();
        Fixtures.inCommand(() -> credits.insert(credit("demo-discarded")));

        credits.restore(snapshot);

        assertEquals(1, credits.all().size());
        assertTrue(credits.findByIngress("demo-provider", "demo-kept").isPresent());
        assertTrue(credits.findByIngress("demo-provider", "demo-discarded").isEmpty());
    }

    @Test
    void uncommittedWritesAreInvisibleToOtherThreads() throws Exception {
        var outbox = new InMemoryOutbox();
        var transfers = new InMemoryTransferRepository(new InMemoryEventLog());
        var transactions = new InMemoryTransactionRunner(transfers, outbox);
        var written = new CountDownLatch(1);
        var writer = Thread.ofVirtual().start(() -> assertThrows(IllegalStateException.class, () ->
                Fixtures.inCommand(() -> transactions.inTransaction(() -> {
                    transfers.insert(transfer("demo-uncommitted"));
                    outbox.append(new OutboxIntent.SendReturn(UUID.randomUUID(), AMOUNT, "demo-uncommitted"), Commands.current());
                    written.countDown();
                    LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
                    throw new IllegalStateException("later write failed");
                }))));
        written.await();

        assertTrue(transfers.findByIdempotency("demo-caller", new IdempotencyKey("demo-uncommitted")).isEmpty());
        assertTrue(outbox.unpublished().isEmpty(), "the relay could deliver a message that was rolled back");
        writer.join();
    }

    private static void assertAlwaysVisible(TransactionalResource store, BooleanSupplier visible) throws Exception {
        var snapshot = store.snapshot();
        var misses = new AtomicInteger();
        var rollbacks = Thread.ofPlatform().start(() -> {
            for (var index = 0; index < ROLLBACKS; index++) {
                store.restore(snapshot);
            }
        });
        while (rollbacks.isAlive()) {
            try {
                if (!visible.getAsBoolean()) {
                    misses.incrementAndGet();
                }
            } catch (IllegalArgumentException missingRow) {
                misses.incrementAndGet();
            }
        }
        rollbacks.join();
        assertEquals(0, misses.get(), "committed row disappeared during a rollback");
    }

    private static Change<Transfer> transfer(String key) {
        return Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey(key), Market.NG, "API",
                TransferProfile.CUSTOMER, AMOUNT, PAYEE, "demo-source-ng", Fixtures.stamp(Market.NG), NOW);
    }

    private static Change<IncomingCredit> credit(String providerRef) {
        return IncomingCredit.receive(Market.NG, "DEMO", "demo-provider", providerRef, AMOUNT, PAYEE,
                "demo-account", Fixtures.stamp(Market.NG), NOW);
    }

    private static Change<PaymentIntent> intent() {
        return PaymentIntent.prepare(Market.NG, "demo-caller", AMOUNT, PAYEE, "API",
                Fixtures.stamp(Market.NG), true, NOW, NOW.plusSeconds(60));
    }
}
