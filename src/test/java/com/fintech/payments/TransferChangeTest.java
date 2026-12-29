package com.fintech.payments;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferEvent;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the save contract for {@code Transfer}: a change carries its events, the
 * repository stores both, and a rollback or a rejected write leaves neither.
 */
class TransferChangeTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());
    private static final Instant NOW = Fixtures.CLOCK.instant();

    private final InMemoryEventLog events = new InMemoryEventLog();
    private final InMemoryTransferRepository transfers = new InMemoryTransferRepository(events);
    private final InMemoryTransactionRunner transactions = new InMemoryTransactionRunner(transfers, events);

    @Test
    void aChangeWithoutAnEventIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Change<>("state", List.of()));
    }

    @Test
    void insertAndUpdateStoreTheirEvents() {
        var received = receive("demo-change-1");
        insert(received);
        update(received.state().id(), 0, transfer -> transfer.validate(NOW));

        assertEquals(List.of("transfer.received", "transfer.validated"), storedTypes());
    }

    @Test
    void rollbackDiscardsTheStateAndItsEvents() {
        var received = receive("demo-change-2");
        insert(received);

        assertThrows(IllegalStateException.class, () -> transactions.inTransaction(() -> {
            update(received.state().id(), 0, transfer -> transfer.validate(NOW));
            throw new IllegalStateException("later write failed");
        }));

        assertEquals(TransferState.RECEIVED, transfers.get(received.state().id()).state());
        assertEquals(List.of("transfer.received"), storedTypes());
    }

    @Test
    void staleUpdateStoresNoEvent() {
        var received = receive("demo-change-3");
        insert(received);

        assertThrows(OptimisticLockException.class,
                () -> update(received.state().id(), 7, transfer -> transfer.validate(NOW)));

        assertEquals(List.of("transfer.received"), storedTypes());
    }

    @Test
    void duplicateInsertStoresNoEvent() {
        insert(receive("demo-change-4"));

        assertThrows(IllegalStateException.class, () -> insert(receive("demo-change-4")));

        assertEquals(List.of("transfer.received"), storedTypes());
    }

    @Test
    void eventForAnotherVersionIsRejectedBeforeAnythingIsStored() {
        var received = receive("demo-change-5");
        insert(received);

        assertThrows(IllegalStateException.class, () -> update(received.state().id(), 0,
                transfer -> new Change<>(transfer.validate(NOW).state(), received.events())));

        assertEquals(TransferState.RECEIVED, transfers.get(received.state().id()).state());
        assertEquals(List.of("transfer.received"), storedTypes());
    }

    @Test
    void eventForAnotherTransferIsRejectedBeforeAnythingIsStored() {
        var received = receive("demo-change-6");
        var other = receive("demo-change-7");

        assertThrows(IllegalStateException.class,
                () -> insert(new Change<>(received.state(), other.events())));

        assertTrue(transfers.all().isEmpty());
        assertTrue(storedTypes().isEmpty());
    }

    @Test
    void eventCarriesTheVersionAndTimeOfItsChange() {
        var validated = received().validate(NOW.plusSeconds(5));
        var event = validated.events().getFirst();

        assertEquals(validated.state().id(), event.aggregateId());
        assertEquals(1, event.aggregateVersion());
        assertEquals(NOW.plusSeconds(5), event.occurredAt());
    }

    @Test
    void chainedChangesKeepTheLastStateAndEveryEventInOrder() {
        var change = receive("demo-chain").then(transfer -> transfer.validate(NOW));

        assertEquals(TransferState.VALIDATED, change.state().state());
        assertEquals(List.of("transfer.received", "transfer.validated"),
                change.events().stream().map(DomainEvent::type).toList());
        insert(change);
        assertEquals(List.of("transfer.received", "transfer.validated"), storedTypes());
    }

    @Test
    void rejectionSaysWhy() {
        var event = assertInstanceOf(TransferEvent.TransferRejected.class,
                received().reject("NO_ROUTE", NOW).events().getFirst());

        assertEquals("NO_ROUTE", event.reason());
    }

    @Test
    void acceptedAttemptNamesTheProviderAndItsReference() {
        var sending = sending();
        var event = assertInstanceOf(TransferEvent.AttemptAccepted.class, outcome(sending, new ProviderOutcome.Accepted("demo-ref")).events().getFirst());

        assertEquals(sending.latestAttempt().id(), event.attemptId());
        assertEquals("demo-provider", event.providerCode());
        assertEquals("demo-ref", event.providerRef());
    }

    @Test
    void failedAttemptSaysWhy() {
        var event = assertInstanceOf(TransferEvent.AttemptFailed.class, outcome(sending(), new ProviderOutcome.Failed(false, "DEMO_DECLINE")).events().getFirst());

        assertEquals("demo-provider", event.providerCode());
        assertEquals("DEMO_DECLINE", event.reason());
    }

    private void insert(Change<Transfer> change) {
        Fixtures.inCommand(() -> {
            transfers.insert(change);
            return null;
        });
    }

    private Transfer update(UUID id, long expectedVersion, Function<Transfer, Change<Transfer>> mutation) {
        return Fixtures.inCommand(() -> {
            var change = mutation.apply(transfers.get(id));
            transfers.update(change, expectedVersion);
            return change.state();
        });
    }

    private List<String> storedTypes() {
        return events.all().stream().map(DomainEvent::type).toList();
    }

    private static Transfer received() {
        return receive("demo-change").state();
    }

    private static Transfer sending() {
        return received().validate(NOW).state()
                .reserveFunds(NOW).state()
                .beginAttempt(Fixtures.decision("demo-provider"), NOW).state();
    }

    private static Change<Transfer> outcome(Transfer transfer, ProviderOutcome outcome) {
        return transfer.recordOutcome(transfer.latestAttempt().id(), outcome, NOW);
    }

    private static Change<Transfer> receive(String key) {
        return Transfer.receive(
                UUID.randomUUID(),
                "demo-caller",
                new IdempotencyKey(key),
                Market.NG,
                "API",
                TransferProfile.CUSTOMER,
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "demo-source-ng",
                Fixtures.stamp(Market.NG),
                NOW
        );
    }
}
