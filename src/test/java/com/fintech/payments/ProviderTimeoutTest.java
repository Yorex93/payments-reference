package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.MapReturnStrategies;
import com.fintech.payments.roles.PaymentsBuilder;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A provider that hangs costs its own payments a wait, and nobody else anything. */
@Timeout(20)
class ProviderTimeoutTest {
    private static final Duration LIMIT = Duration.ofMillis(50);

    private final TestClock clock = new TestClock();
    private final HangingProvider hanging = new HangingProvider();
    private final ScriptedOutboundProvider spare = new ScriptedOutboundProvider("demo-ng-spare", Market.NG);

    @Test
    void aProviderThatHangsLeavesTheOutcomeUnknownAndTheHoldInPlace() {
        var platform = builder().build();

        var transfer = send(platform);

        assertEquals(TransferState.UNKNOWN, transfer.state());
        assertEquals("PROVIDER_TIMEOUT", transfer.failureReason());
        assertEquals(0, spare.submitCount(), "it may have paid");
    }

    @Test
    void aHangingStatusQueryIsAskedAgainLaterAndNotAtOnce() {
        var platform = builder().build();
        var transfer = send(platform);
        clock.advance(Duration.ofMinutes(1));

        platform.scheduler().runStatusChecks(clock.instant());

        var asked = platform.transfers().get(transfer.id());
        assertEquals(TransferState.UNKNOWN, asked.state());
        assertTrue(asked.nextStatusCheckAt().isAfter(clock.instant()));
    }

    @Test
    void recoveryMayNotStartWhileACallCanStillBeRunning() {
        var tooSoon = builder().bulkhead(1, Duration.ofSeconds(2)).providerTimeout(Duration.ofSeconds(30)).recoverAfter(Duration.ofSeconds(32));

        assertThrows(IllegalArgumentException.class, tooSoon::build);
    }

    /** Egypt and South Africa cannot tell a repeated return from a new one, so silence is not a failure. */
    @Test
    void aReturnSchemeThatHangsLeavesTheOutcomeUnknown() {
        var released = new CountDownLatch(1);
        var strategies = Arrays.stream(Market.values()).collect(Collectors.toMap(market -> market, market -> (ReturnStrategy) new ReturnStrategy() {
            @Override
            public Market market() {
                return market;
            }

            @Override
            public ReturnResult execute(ReturnInstruction instruction) {
                try {
                    released.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        }));

        var result = new MapReturnStrategies(strategies, Duration.ofMillis(50)).forMarket(Market.EG).execute(null);
        released.countDown();

        assertEquals(new ProviderOutcome.Unknown("RETURN_TIMEOUT"), result.outcome());
    }

    @Test
    void aProviderThatKeepsHangingIsAvoidedForAWhile() {
        var platform = builder().health(new HealthScorer(clock, 4, 2, Duration.ofMinutes(1))).build();
        spare.scriptSubmit(new ProviderOutcome.Succeeded("demo-spare"));
        send(platform);
        send(platform);

        assertEquals(TransferState.COMPLETED, send(platform).state());
        assertEquals(1, spare.submitCount());

        clock.advance(Duration.ofMinutes(1));
        assertEquals(TransferState.UNKNOWN, send(platform).state(), "it gets another chance, or it would stay out for good");
    }

    @Test
    void aDeclinedPaymentSaysNothingAboutTheProvider() {
        var health = new HealthScorer(clock, 4, 2, Duration.ofMinutes(1));
        var platform = builder().health(health).build();
        hanging.answer = new ProviderOutcome.Failed(false, "NO_SUCH_ACCOUNT");
        for (var payment = 0; payment < 4; payment++) {
            spare.scriptSubmit(new ProviderOutcome.Succeeded("demo-spare"));
            send(platform);
        }

        assertEquals(4, hanging.submits, "wrong account numbers must not close a route for everyone");
    }

    private PaymentsBuilder builder() {
        return PaymentsComposition.builder()
                .clock(clock)
                .provider(hanging)
                .provider(spare)
                .providerTimeout(LIMIT)
                .bulkhead(8, LIMIT)
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(hanging.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                        Fixtures.candidate(spare.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 10)));
    }

    private Transfer send(PaymentsComposition platform) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey(intent.id().toString()), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
    }

    private static final class HangingProvider extends ScriptedOutboundProvider {
        private volatile ProviderOutcome answer;
        private volatile int submits;

        private HangingProvider() {
            super("demo-ng-hanging", Market.NG);
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            submits++;
            return answer == null ? hang() : answer;
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            return hang();
        }

        private static ProviderOutcome hang() {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("connection closed");
        }
    }
}
