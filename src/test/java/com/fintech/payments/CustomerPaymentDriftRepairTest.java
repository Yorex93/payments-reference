package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.command.OutboundProjections;
import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentDriftRepair.Result;
import com.fintech.payments.projection.CustomerPaymentDriftRepair;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.projection.CustomerPaymentProjector;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.MegaMerchantShards;
import com.fintech.payments.projection.memory.InMemoryCustomerPaymentStore;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.roles.PaymentsScheduler;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins drift repair: a missing customer row and a version-lagging row are rewritten
 * through the same projector the outbox uses.
 */
class CustomerPaymentDriftRepairTest {
    @Test
    void repairsMissingAndLaggingRows() {
        var nip = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync-ref"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(nip)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        var intent = platform.api().prepare(new PrepareCommand(
                Market.NG,
                "demo-caller",
                new Money(250_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "API",
                Fixtures.stamp(Market.NG)
        ));
        var transfer = platform.api().confirm(new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey("demo-drift-1"),
                TransferProfile.CUSTOMER,
                "demo-source-ng",
                Market.NG
        ));
        var key = new CustomerPaymentKey(transfer.id(), CustomerPaymentLeg.DEBIT);
        var current = platform.customerPayments().find(key).orElseThrow();

        // Simulate a lost projection by replacing the store with a lagging copy.
        var laggingStore = platform.customerPayments();
        laggingStore.upsert(new CustomerPayment(
                current.paymentId(),
                current.leg(),
                current.customerAccountId(),
                current.source(),
                CustomerPaymentStatus.PROCESSING,
                current.amount(),
                current.market(),
                current.sourceVersion() + 5,
                current.shardId(),
                current.createdAt(),
                current.updatedAt()
        ));
        // Force a lag by writing a lower version into a fresh store used by repair.
        var isolated = new InMemoryCustomerPaymentStore();
        isolated.upsert(new CustomerPayment(
                current.paymentId(),
                current.leg(),
                current.customerAccountId(),
                current.source(),
                CustomerPaymentStatus.PENDING,
                current.amount(),
                current.market(),
                0,
                current.shardId(),
                current.createdAt(),
                current.updatedAt()
        ));
        var source = OutboundProjections.customerPayment(transfer);

        assertEquals(Result.WAS_BEHIND, repair(isolated, source));
        assertEquals(CustomerPaymentStatus.COMPLETED, isolated.find(key).orElseThrow().status());
        assertEquals(transfer.version(), isolated.find(key).orElseThrow().sourceVersion());
        assertEquals(Result.CURRENT, repair(isolated, source));

        var empty = new InMemoryCustomerPaymentStore();
        assertEquals(Result.WAS_MISSING, repair(empty, source));
        assertEquals(CustomerPaymentStatus.COMPLETED, empty.find(key).orElseThrow().status());

        // The live store already holds this row at a later version.
        assertEquals(new PaymentsScheduler.RepairReport(0, 0, 0), platform.scheduler().repairCustomerPayments(Instant.EPOCH));
    }

    /** One timeout among thousands of rows would otherwise make the next run repeat all of them, and so on. */
    @Test
    void aRowThatFailsOnceIsTriedAgainInTheSameRun() {
        var stores = PaymentStores.inMemory(new InMemoryEventLog(), Fixtures.CLOCK);
        var failures = new AtomicInteger();
        var flaky = (CustomerPaymentStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CustomerPaymentStore.class}, (_, method, args) -> {
            if (method.getName().equals("find") && failures.getAndDecrement() > 0) {
                throw new IllegalStateException("demo-timeout");
            }
            try {
                return method.invoke(stores.customerPayments(), args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
        var nip = new SyncNipProvider("demo-ng-nip-a").scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync-ref"));
        var platform = PaymentsComposition.builder().clock(Fixtures.CLOCK).provider(nip)
                .stores(new PaymentStores(stores.transactions(), stores.intents(), stores.transfers(), stores.credits(), stores.internalCredits(),
                        stores.outbox(), stores.commandLog(), flaky, stores.readModel(), stores.providerMessages(), stores.providerSwitches(),
                        stores.ledgerDifferences(), stores.jobPositions()))
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey("demo-flaky"),
                TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));

        failures.set(1);
        assertEquals(new PaymentsScheduler.RepairReport(0, 0, 0), platform.scheduler().repairCustomerPayments(Instant.EPOCH));
        failures.set(100);
        assertEquals(1, platform.scheduler().repairCustomerPayments(Instant.EPOCH).failed(), "a row that always fails is not tried for ever");

        // The job does not count as done until the row is right, and then it has come as far as when it began.
        assertThrows(IllegalStateException.class, () -> platform.scheduler().repairRecentCustomerPayments());
        assertEquals(Optional.empty(), stores.jobPositions().position("repair-customer-payments"));
        failures.set(0);
        platform.scheduler().repairRecentCustomerPayments();
        assertEquals(Optional.of(Fixtures.CLOCK.instant()), stores.jobPositions().position("repair-customer-payments"));
    }

    private Result repair(CustomerPaymentStore store, CustomerPaymentSnapshot source) {
        return new CustomerPaymentDriftRepair(store, new CustomerPaymentProjector(store, new MegaMerchantShards()),
                new InMemoryTransactionRunner()).repair(source);
    }
}
