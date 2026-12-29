package com.fintech.payments;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the optimistic lock on POS acceptance. Concurrent accept and timeout share one
 * expected version; exactly one of them applies. The loser is {@code Unchanged}, and the
 * ledger does not both settle and return the same escrow.
 */
class PosAcceptanceRaceTest {
    private static final String TERMINAL = "demo-terminal-1001";
    private static final Money AMOUNT = new Money(64_000, Market.NG.currency());

    @Test
    void concurrentAcceptAndTimeoutLetOnlyOneWin() throws Exception {
        var outcomes = new ProviderOutcome[25];
        for (var index = 0; index < outcomes.length; index++) {
            outcomes[index] = new ProviderOutcome.Succeeded("demo-race-return-" + index);
        }
        var nip = new SyncNipProvider("demo-ng-nip-a").scriptSubmit(outcomes);
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .acceptanceWindow(Duration.ZERO)
                .provider(nip)
                .inboundProvider(new NgPosInboundAdapter())
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .account(Market.NG, TERMINAL, new ResolvedAccount(
                        TERMINAL,
                        "demo-beneficiary-terminal",
                        new DestinationPolicy("POS_TERMINAL", "demo-terminal-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-merchant-settlement-9")
                ))
                .build();

        for (var attempt = 0; attempt < 25; attempt++) {
            raceOnce(platform, "demo-pos-race-" + attempt);
        }
    }

    private static void raceOnce(PaymentsComposition platform, String providerRef) throws Exception {
        var credit = platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE,
                Market.NG,
                NgPosInboundAdapter.METHOD,
                providerRef,
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                TERMINAL,
                Fixtures.stamp(Market.NG),
                Fixtures.CLOCK.instant()
        ));
        assertEquals(IncomingCreditState.AWAITING_ACCEPTANCE, credit.state());
        var version = credit.version();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var results = new ConcurrentLinkedQueue<DecisionResult>();
        var errors = new ConcurrentLinkedQueue<Throwable>();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            executor.submit(() -> run(ready, start, errors, () ->
                    results.add(platform.api().accept(credit.id(), version, "demo-merchant"))));
            executor.submit(() -> run(ready, start, errors, () ->
                    results.add(platform.scheduler().fireAcceptanceTimeout(credit.id(), version, Fixtures.CLOCK.instant()))));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
        }

        assertTrue(errors.isEmpty(), () -> errors.toString());
        var applied = new ArrayList<DecisionResult.Applied>();
        var unchanged = new ArrayList<DecisionResult.Unchanged>();
        for (var result : results) {
            switch (result) {
                case DecisionResult.Applied won -> applied.add(won);
                case DecisionResult.Unchanged lost -> unchanged.add(lost);
            }
        }
        assertEquals(1, applied.size());
        assertEquals(1, unchanged.size());

        var stored = platform.credits().get(credit.id());
        var settled = platform.ledger().applied(LedgerKeys.settle(credit.id()));
        var returned = platform.ledger().applied(LedgerKeys.fundReturn(credit.id()));
        assertTrue(platform.ledger().applied(LedgerKeys.escrow(credit.id())));
        assertTrue(settled ^ returned);
        if (settled) {
            assertEquals(IncomingCreditState.CREDITED, stored.state());
        } else {
            assertEquals(IncomingCreditState.RETURNED, stored.state());
            assertEquals(TransferProfile.RETURN, returnProfile(platform, credit.id()));
        }
    }

    private static TransferProfile returnProfile(PaymentsComposition platform, UUID creditId) {
        return platform.transfers().all().stream()
                .filter(transfer -> transfer.idempotencyKey().value().equals("return-transfer:" + creditId))
                .findFirst()
                .orElseThrow()
                .profile();
    }

    private static void run(CountDownLatch ready, CountDownLatch start, ConcurrentLinkedQueue<Throwable> errors, Runnable action) {
        try {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            action.run();
        } catch (Throwable throwable) {
            errors.add(throwable);
        }
    }
}
