package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ng.AsyncNipProvider;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the unknown fence on the asynchronous Nigeria provider: a timeout does not
 * failover and does not release {@code hold:{id}}. A later status query is what
 * resolves the open attempt.
 */
class NgOutboundUnknownTest {
    private static final Money AMOUNT = new Money(180_000, Market.NG.currency());

    @Test
    void unknownDoesNotFailOverOrReleaseAndStatusQueryResolvesIt() {
        var async = new AsyncNipProvider("demo-ng-nip-async")
                .scriptSubmit(new ProviderOutcome.Unknown("DEMO_TIMEOUT"))
                .scriptStatus(new ProviderOutcome.Succeeded("demo-ng-tsq-ref"));
        var spare = new SyncNipProvider("demo-ng-nip-b")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-should-not-send"));
        var platform = platform(async, spare);
        var transfer = confirm(platform, "demo-unknown-1");

        assertEquals(TransferState.UNKNOWN, transfer.state());
        assertEquals(1, transfer.attempts().size());
        assertEquals(AttemptState.UNKNOWN, transfer.attempts().getFirst().state());
        assertEquals("demo-ng-nip-async", transfer.attempts().getFirst().providerCode());
        assertEquals(1, async.submitCount());
        assertEquals(0, spare.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.post(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));

        platform.scheduler().runStatusChecks(Fixtures.CLOCK.instant().plusSeconds(10));
        var completed = platform.transfers().get(transfer.id());
        assertEquals(TransferState.COMPLETED, completed.state());
        assertEquals(AttemptState.SUCCEEDED, completed.attempts().getFirst().state());
        assertEquals(1, async.submitCount());
        assertEquals(1, async.statusCount());
        assertEquals(transfer.providerReference(), async.statusQueries().getFirst().providerReference());
        assertEquals(0, spare.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.hold(transfer.id())));
    }

    @Test
    void moneyMovedFailureDoesNotFailOverOrRelease() {
        var async = new AsyncNipProvider("demo-ng-nip-async")
                .scriptSubmit(new ProviderOutcome.Failed(true, "DEMO_MONEY_MAY_HAVE_MOVED"));
        var spare = new SyncNipProvider("demo-ng-nip-b")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-should-not-send"));
        var platform = platform(async, spare);
        var transfer = confirm(platform, "demo-money-moved");

        assertEquals(TransferState.UNKNOWN, transfer.state());
        assertEquals(1, transfer.attempts().size());
        assertEquals(0, spare.submitCount());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    private static PaymentsComposition platform(ScriptedOutboundProvider async, ScriptedOutboundProvider spare) {
        return PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(async)
                .provider(spare)
                .policy(Fixtures.priority(
                        Market.NG,
                        true,
                        Fixtures.candidate(async.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 5),
                        Fixtures.candidate(spare.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 15)
                ))
                .build();
    }

    private static Transfer confirm(PaymentsComposition platform, String key) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.NG,
                "demo-caller",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112299"),
                "API",
                Fixtures.stamp(Market.NG)
        ));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey(key),
                TransferProfile.CUSTOMER,
                "demo-source-ng",
                Market.NG
        ));
    }
}
