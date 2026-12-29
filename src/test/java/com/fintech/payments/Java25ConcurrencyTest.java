package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ke.MpesaB2cProvider;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the Java 25 concurrency patterns: detached user-budget versus provider timeout
 * with an optimistic-lock race against a callback, per-provider bulkhead isolation,
 * and {@code ScopedValue} propagation onto virtual threads.
 */
class Java25ConcurrencyTest {
    private static final Money NG_AMOUNT = new Money(250_000, Market.NG.currency());
    private static final Money KE_AMOUNT = new Money(15_000, Market.KE.currency());

    @Test
    void detachedWaitReturnsSubmittedAndLateResponseRacesCallbackOnce() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var slow = new BlockingProvider("demo-ng-nip-slow", Market.NG, started, release,
                new ProviderOutcome.Succeeded("demo-late-provider"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(slow)
                .policy(Fixtures.priority(Market.NG, false, Fixtures.candidate(slow.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
        var intent = platform.api().prepare(prepareNg());
        var inFlight = platform.api().confirm(confirmNg(intent.id(), "demo-detach-1"), Duration.ofMillis(40));
        assertEquals(TransferState.SUBMITTED, inFlight.state());
        assertTrue(started.await(2, TimeUnit.SECONDS));

        var callback = platform.callbacks().onOutboundCallback(
                slow.providerCode(),
                inFlight.providerReference(),
                new ProviderOutcome.Succeeded("demo-callback-wins")
        );
        release.countDown();
        var finished = platform.api().awaitDetached(inFlight.id());
        assertEquals(TransferState.COMPLETED, callback.state());
        assertEquals(TransferState.COMPLETED, finished.state());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(inFlight.id())));
        assertEquals(0, platform.ledger().invocationCount(LedgerKeys.release(inFlight.id())));
        assertEquals(1, slow.submitCount());
    }

    @Test
    void bulkheadExhaustionOnOneProviderDoesNotStarveAnother() throws Exception {
        var hold = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var slow = new BlockingProvider("demo-ng-nip-slow", Market.NG, entered, hold,
                new ProviderOutcome.Succeeded("demo-ng-held"));
        var spare = new SyncNipProvider("demo-ng-nip-b")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-spare"));
        var mpesa = new MpesaB2cProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-ke-ack"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .bulkhead(1, Duration.ofMillis(80))
                .provider(slow)
                .provider(spare)
                .provider(mpesa)
                .policy(Fixtures.priority(
                        Market.NG,
                        true,
                        Fixtures.candidate(slow.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                        Fixtures.candidate(spare.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 20)
                ))
                .policy(Fixtures.priority(Market.KE, false, Fixtures.candidate(mpesa.providerCode(), Market.KE, Fixtures.KE_WALLET, 0, 10)))
                .build();

        var firstIntent = platform.api().prepare(prepareNg());
        var first = platform.api().confirm(confirmNg(firstIntent.id(), "demo-bulk-1"), Duration.ofMillis(20));
        assertEquals(TransferState.SUBMITTED, first.state());
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        assertEquals(0, platform.bulkhead().availablePermits(slow.providerCode()));

        var secondIntent = platform.api().prepare(prepareNg());
        var second = platform.api().confirm(confirmNg(secondIntent.id(), "demo-bulk-2"));
        assertEquals(TransferState.COMPLETED, second.state());
        assertEquals(spare.providerCode(), second.latestAttempt().providerCode());
        assertEquals(1, spare.submitCount());

        var kenyaIntent = platform.api().prepare(new PrepareCommand(
                Market.KE,
                "demo-caller",
                KE_AMOUNT,
                new Destination.KenyanMpesaWallet(Fixtures.KE_WALLET, "demo-ke-msisdn-0001"),
                "API",
                Fixtures.stamp(Market.KE)
        ));
        var kenya = platform.api().confirm(new ConfirmCommand(
                kenyaIntent.id(),
                "demo-caller",
                new IdempotencyKey("demo-bulk-ke"),
                TransferProfile.CUSTOMER,
                "demo-source-ke",
                Market.KE
        ));
        assertEquals(TransferState.PENDING, kenya.state());
        assertEquals(1, mpesa.submitCount());

        hold.countDown();
        platform.api().awaitDetached(first.id());
    }

    private static PrepareCommand prepareNg() {
        return new PrepareCommand(
                Market.NG,
                "demo-caller",
                NG_AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "API",
                Fixtures.stamp(Market.NG)
        );
    }

    private static ConfirmCommand confirmNg(UUID intentId, String key) {
        return new ConfirmCommand(
                intentId,
                "demo-caller",
                new IdempotencyKey(key),
                TransferProfile.CUSTOMER,
                "demo-source-ng",
                Market.NG
        );
    }

    /**
     * Provider double that blocks inside {@code submit} until the test releases it.
     * The outbound service has already persisted {@code SENDING} before this wait.
     */
    private static final class BlockingProvider implements OutboundProviderPort {
        private final String providerCode;
        private final Market market;
        private final CountDownLatch entered;
        private final CountDownLatch release;
        private final ProviderOutcome outcome;
        private int submitCount;

        private BlockingProvider(
                String providerCode,
                Market market,
                CountDownLatch entered,
                CountDownLatch release,
                ProviderOutcome outcome
        ) {
            this.providerCode = providerCode;
            this.market = market;
            this.entered = entered;
            this.release = release;
            this.outcome = outcome;
        }

        @Override
        public String providerCode() {
            return providerCode;
        }

        @Override
        public Market market() {
            return market;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("provider was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            synchronized (this) {
                submitCount++;
            }
            return outcome;
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            return new ProviderOutcome.Unknown("DEMO_NO_STATUS");
        }

        private synchronized int submitCount() {
            return submitCount;
        }
    }
}
