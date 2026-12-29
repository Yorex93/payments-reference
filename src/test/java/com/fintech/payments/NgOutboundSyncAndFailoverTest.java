package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferEvent;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.routing.ProviderCandidate;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins synchronous Nigeria behaviour: a definite failure with {@code moneyMoved == false}
 * may open one more attempt, and only after the first attempt is closed. Success captures
 * with {@code post:{id}}. A second confirm with the same caller and key returns the
 * original transfer.
 */
class NgOutboundSyncAndFailoverTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());

    @Test
    void syncSuccessCapturesTheHoldOnce() {
        var provider = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync-ref"));
        var platform = platform(true, provider, new SyncNipProvider("demo-ng-nip-b"));
        var transfer = confirm(platform, "demo-sync-1");

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(1, transfer.attempts().size());
        assertEquals(AttemptState.SUCCEEDED, transfer.attempts().getFirst().state());
        assertEquals(1, provider.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.hold(transfer.id())));
        assertEquals("COMPLETED", platform.readModel().find(transfer.id()).orElseThrow().state());
        assertTrue(platform.events().all().stream().anyMatch(TransferEvent.TransferCompleted.class::isInstance));
        assertNotEquals(transfer.destination().identifier(), transfer.destination().fingerprint());

        var again = confirm(platform, "demo-sync-1");
        assertEquals(transfer.id(), again.id());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.hold(transfer.id())));
        assertEquals(0, platform.workers().relayOutbox());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(transfer.id())));

    }

    @Test
    void definiteFailureFailsOverFromProviderAToProviderB() {
        var providerA = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Failed(false, "DEMO_DECLINE"));
        var providerB = new SyncNipProvider("demo-ng-nip-b")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-failover-ref"));
        var platform = platform(true, providerA, providerB);
        var transfer = confirm(platform, "demo-failover-1");

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(2, transfer.attempts().size());
        assertEquals("demo-ng-nip-a", transfer.attempts().get(0).providerCode());
        assertEquals(AttemptState.FAILED, transfer.attempts().get(0).state());
        assertEquals("demo-ng-nip-b", transfer.attempts().get(1).providerCode());
        assertEquals(AttemptState.SUCCEEDED, transfer.attempts().get(1).state());
        assertEquals(1, providerA.submitCount());
        assertEquals(1, providerB.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.hold(transfer.id())));
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(transfer.id())));
    }

    @Test
    void failoverDisabledReleasesTheHold() {
        var providerA = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Failed(false, "DEMO_DECLINE"));
        var providerB = new SyncNipProvider("demo-ng-nip-b")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-should-not-send"));
        var platform = platform(false, providerA, providerB);
        var transfer = confirm(platform, "demo-no-failover");

        assertEquals(TransferState.FUNDS_RELEASED, transfer.state());
        assertEquals(1, transfer.attempts().size());
        assertEquals(0, providerB.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    @Test
    void noRouteRejectsBeforeAnyHold() {
        var provider = new SyncNipProvider("demo-ng-nip-a");
        var otherBank = new InstitutionId("demo-ng-other-bank");
        var platform = PaymentsComposition.builder().account(Market.NG, "0001112223", Fixtures.account("0001112223")).account(Market.NG, "0001112224", Fixtures.account("0001112224"))
                .clock(Fixtures.CLOCK)
                .provider(provider)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, otherBank, 0, 10)))
                .build();
        var intent = platform.api().prepare(prepare(new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223")));
        assertFalse(intent.routeAvailable());
        var transfer = platform.api().confirm(confirm(intent.id(), "demo-no-route"));
        assertEquals(TransferState.REJECTED, transfer.state());
        assertEquals("NO_ROUTE", transfer.failureReason());
        assertTrue(transfer.attempts().isEmpty());
        assertTrue(platform.ledger().receipts().isEmpty());
        assertEquals(0, provider.submitCount());
    }

    @Test
    void internalProfileCompletesWithoutAProvider() {
        var provider = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("unused"));
        var platform = platform(true, provider);
        var intent = platform.api().prepare(prepare(new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112224")));
        var transfer = platform.api().confirm(new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey("demo-internal-1"),
                TransferProfile.INTERNAL,
                "demo-source-ng",
                Market.NG
        ));
        assertEquals(TransferState.COMPLETED, transfer.state());
        assertTrue(transfer.attempts().isEmpty());
        assertEquals(0, provider.submitCount());
        assertEquals(1, platform.internalCredits().all().size());
        assertEquals(transfer.id(), platform.internalCredits().all().getFirst().sourceTransferId());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    private static PaymentsComposition platform(boolean failover, ScriptedOutboundProvider... providers) {
        var builder = PaymentsComposition.builder().account(Market.NG, "0001112223", Fixtures.account("0001112223")).account(Market.NG, "0001112224", Fixtures.account("0001112224")).clock(Fixtures.CLOCK);
        var candidates = new ProviderCandidate[providers.length];
        for (var index = 0; index < providers.length; index++) {
            builder.provider(providers[index]);
            candidates[index] = Fixtures.candidate(providers[index].providerCode(), Market.NG, Fixtures.NG_BANK, index, 10L + index);
        }
        builder.policy(Fixtures.priority(Market.NG, failover, candidates));
        return builder.build();
    }

    private static Transfer confirm(PaymentsComposition platform, String key) {
        var intent = platform.api().prepare(prepare(new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223")));
        return platform.api().confirm(confirm(intent.id(), key));
    }

    private static PrepareCommand prepare(Destination destination) {
        return new PrepareCommand(Market.NG, "demo-caller", AMOUNT, destination, "MOBILE", Fixtures.stamp(Market.NG));
    }

    private static ConfirmCommand confirm(UUID intentId, String key) {
        return new ConfirmCommand(intentId, "demo-caller", new IdempotencyKey(key), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG);
    }
}
