package com.fintech.payments;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.OutboundCallbackRequest;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.ProviderSubmit;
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

/** A provider's callback may only free the money when it says outright that none moved. */
class OutboundCallbackTest {
    private final ScriptedOutboundProvider first = new SyncNipProvider("demo-ng-first")
            .scriptSubmit(new ProviderOutcome.Accepted("demo-ack"));
    private ProviderOutcome secondAnswer = new ProviderOutcome.Succeeded("demo-second");
    private final ScriptedOutboundProvider second = new ScriptedOutboundProvider("demo-ng-second", Market.NG) {
        @Override
        public synchronized ProviderOutcome submit(ProviderSubmit request) {
            scriptSubmit(secondAnswer);
            return super.submit(request);
        }
    };
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(Fixtures.CLOCK)
            .provider(first)
            .provider(second)
            .policy(Fixtures.priority(Market.NG, true,
                    Fixtures.candidate(first.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                    Fixtures.candidate(second.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 10)))
            .build();

    @Test
    void aFailureThatDoesNotSayWhetherMoneyMovedIsUnknown() {
        var pending = pending("demo-silent");

        var after = failed(pending, null);

        assertEquals(TransferState.UNKNOWN, after.state());
        assertEquals(0, second.submitCount());
        assertFalse(platform.ledger().applied(LedgerKeys.release(pending.id())));
    }

    @Test
    void aFailureThatSaysNoMoneyMovedTriesTheNextProvider() {
        var after = failed(pending("demo-clear"), false);

        assertEquals(TransferState.COMPLETED, after.state());
        assertEquals(1, second.submitCount());
    }

    @Test
    void aLateSuccessAfterTheMoneyWasReleasedIsOnRecordAndMovesNothing() {
        var released = releasedAfterBothDecline("demo-late-paid");

        var after = platform.callbacks().onOutboundCallback(
                first.providerCode(), released.providerReference(), new ProviderOutcome.Succeeded("demo-paid-after-all"));

        assertEquals(TransferState.FUNDS_RELEASED, after.state());
        assertEquals("transfer.outcome_disputed", platform.events().all().getLast().type());
        assertFalse(platform.ledger().applied(LedgerKeys.post(released.id())));
        var again = platform.callbacks().onOutboundCallback(
                first.providerCode(), released.providerReference(), new ProviderOutcome.Succeeded("demo-paid-after-all"));
        assertEquals(after, again, "a repeated callback adds nothing");
    }

    @Test
    void aRepeatedFailureIsNotADispute() {
        var released = releasedAfterBothDecline("demo-twice-declined");

        assertEquals(released, failed(released, false));
        assertEquals(released, platform.callbacks().onOutboundCallback(
                first.providerCode(), released.providerReference(), new ProviderOutcome.Accepted("demo-out-of-order")));
    }

    private Transfer releasedAfterBothDecline(String key) {
        secondAnswer = new ProviderOutcome.Failed(false, "DEMO_DECLINED");
        var released = failed(pending(key), false);
        assertEquals(TransferState.FUNDS_RELEASED, released.state());
        return released;
    }

    private Transfer failed(Transfer pending, Boolean moneyMoved) {
        var request = new OutboundCallbackRequest(
                first.providerCode(), pending.providerReference(), "FAILED", null, moneyMoved, "DEMO_DECLINED");
        return platform.callbacks().onOutboundCallback(
                request.providerCode(), request.providerReference(), WebMappings.outcome(request));
    }

    private Transfer pending(String key) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(250_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "MOBILE", Fixtures.stamp(Market.NG)));
        var transfer = platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
        assertEquals(TransferState.PENDING, transfer.state());
        return transfer;
    }
}
