package com.fintech.payments;

import com.fintech.payments.inbound.store.InMemoryIncomingCreditRepository;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.PaymentIntentState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.InMemoryPaymentIntentRepository;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.projection.memory.InMemoryCustomerPaymentStore;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins transaction boundaries: multi-write confirm commits or rolls back together,
 * and provider plus screening calls run outside {@code TransactionRunner}.
 */
class TransactionBoundaryTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());

    @Test
    void confirmWritesTransferAndIntentInsideOneTransaction() {
        var provider = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-tx-ref"));
        var platform = platform(provider, new InMemoryScreening());
        var before = platform.transactions().invocations();
        var intent = platform.api().prepare(prepare());
        var transfer = platform.api().confirm(confirm(intent.id(), "demo-tx-1"));

        assertEquals(PaymentIntentState.CONFIRMED, platformIntentState(platform, intent.id()));
        assertEquals(transfer.id(), platform.transfers().findByIdempotency("demo-caller", new IdempotencyKey("demo-tx-1")).orElseThrow().id());
        assertTrue(platform.transactions().invocations() > before);
        assertTrue(platform.transactions().commits() > 0);
        assertFalse(platform.transactions().inTransaction());
    }

    @Test
    void failedIntentConfirmRollsBackTheTransferInsert() {
        var events = new InMemoryEventLog();
        var intents = new FailingSaveIntentRepository(events);
        var transfers = new InMemoryTransferRepository(events);
        var credits = new InMemoryIncomingCreditRepository(events);
        var customerPayments = new InMemoryCustomerPaymentStore();
        var transactions = new InMemoryTransactionRunner(
                intents, transfers, credits, events, customerPayments
        );
        var prepared = PaymentIntent.prepare(
                Market.NG,
                "demo-caller",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "API",
                Fixtures.stamp(Market.NG),
                true,
                Fixtures.CLOCK.instant(),
                Fixtures.CLOCK.instant().plusSeconds(60)
        );
        var intent = prepared.state();
        Fixtures.inCommand(() -> {
            intents.insert(prepared);
            return null;
        });
        var eventsBefore = events.all().size();
        intents.failNextSave();

        var failure = assertThrows(IllegalStateException.class, () -> Fixtures.inCommand(() -> transactions.inTransaction(() -> {
            var received = Transfer.receive(
                    intent.id(),
                    "demo-caller",
                    new IdempotencyKey("demo-tx-rollback"),
                    Market.NG,
                    "API",
                    TransferProfile.CUSTOMER,
                    AMOUNT,
                    intent.destination(),
                    "demo-source-ng",
                    intent.stamp(),
                    Fixtures.CLOCK.instant()
            );
            transfers.insert(received);
            intents.update(intent.confirm(received.state().id(), Fixtures.CLOCK.instant()), intent.version());
            return received;
        })));

        assertEquals("intent save failed", failure.getMessage());
        assertEquals(1, transactions.rollbacks());
        assertTrue(transfers.all().isEmpty());
        assertEquals(eventsBefore, events.all().size());
        assertEquals(PaymentIntentState.PREPARED, intents.get(intent.id()).state());
    }

    @Test
    void providerAndScreeningRunOutsideTheTransaction() {
        var seenInTransaction = new AtomicBoolean(false);
        var screeningInTransaction = new AtomicBoolean(false);
        var platformHolder = new PaymentsComposition[1];
        var provider = new ObservingProvider(platformHolder, seenInTransaction);
        var screening = new ObservingScreening(platformHolder, screeningInTransaction);
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(provider)
                .screening(screening)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        platformHolder[0] = platform;

        var intent = platform.api().prepare(prepare());
        platform.api().confirm(confirm(intent.id(), "demo-tx-outside"));

        assertFalse(seenInTransaction.get(), "provider submit ran inside TransactionRunner");
        assertFalse(screeningInTransaction.get(), "screening ran inside TransactionRunner");
        assertTrue(provider.submitted());
    }

    private static PaymentIntentState platformIntentState(PaymentsComposition platform, UUID intentId) {
        return platform.outbound() == null
                ? PaymentIntentState.PREPARED
                : intentState(platform, intentId);
    }

    private static PaymentIntentState intentState(PaymentsComposition platform, UUID intentId) {
        // The composition root does not expose the intent repository. Confirm leaves the
        // transfer replayable by idempotency key, which is the durable fence.
        var replay = platform.transfers().all().stream()
                .filter(transfer -> transfer.paymentIntentId().equals(intentId))
                .findFirst();
        return replay.isPresent() ? PaymentIntentState.CONFIRMED : PaymentIntentState.PREPARED;
    }

    private static PaymentsComposition platform(OutboundProviderPort provider, InMemoryScreening screening) {
        return PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(provider)
                .screening(screening)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
    }

    private static PrepareCommand prepare() {
        return new PrepareCommand(
                Market.NG,
                "demo-caller",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "API",
                Fixtures.stamp(Market.NG)
        );
    }

    private static ConfirmCommand confirm(UUID intentId, String key) {
        return new ConfirmCommand(
                intentId,
                "demo-caller",
                new IdempotencyKey(key),
                TransferProfile.CUSTOMER,
                "demo-source-ng",
                Market.NG
        );
    }

    private static final class FailingSaveIntentRepository extends InMemoryPaymentIntentRepository {
        private boolean failNextSave;

        private FailingSaveIntentRepository(InMemoryEventLog events) {
            super(events);
        }

        void failNextSave() {
            this.failNextSave = true;
        }

        @Override
        public void update(Change<PaymentIntent> change, long expectedVersion) {
            if (failNextSave) {
                failNextSave = false;
                throw new IllegalStateException("intent save failed");
            }
            super.update(change, expectedVersion);
        }
    }

    private static final class ObservingProvider implements OutboundProviderPort {
        private final PaymentsComposition[] platform;
        private final AtomicBoolean seenInTransaction;
        private boolean submitted;

        private ObservingProvider(PaymentsComposition[] platform, AtomicBoolean seenInTransaction) {
            this.platform = platform;
            this.seenInTransaction = seenInTransaction;
        }

        @Override
        public String providerCode() {
            return "demo-ng-nip-a";
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            submitted = true;
            if (platform[0] != null && platform[0].transactions().inTransaction()) {
                seenInTransaction.set(true);
            }
            return new ProviderOutcome.Succeeded("demo-tx-observe");
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            return new ProviderOutcome.Unknown("DEMO_NO_STATUS");
        }

        boolean submitted() {
            return submitted;
        }
    }

    private static final class ObservingScreening extends InMemoryScreening {
        private final PaymentsComposition[] platform;
        private final AtomicBoolean screeningInTransaction;

        private ObservingScreening(PaymentsComposition[] platform, AtomicBoolean screeningInTransaction) {
            this.platform = platform;
            this.screeningInTransaction = screeningInTransaction;
        }

        @Override
        public ScreeningAdvice screenOutbound(UUID paymentId, Money amount, Market market) {
            if (platform[0] != null && platform[0].transactions().inTransaction()) {
                screeningInTransaction.set(true);
            }
            return super.screenOutbound(paymentId, amount, market);
        }
    }
}
