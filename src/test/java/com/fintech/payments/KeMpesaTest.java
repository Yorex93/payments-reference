package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ke.MpesaB2cProvider;
import com.fintech.payments.providers.ke.MpesaInboundAdapter;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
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
 * Pins Kenya: an outbound payout stays {@code PENDING} on {@code Accepted} until the
 * callback, and inbound C2B and STK notifications normalise through the Kenya adapter
 * without a market branch in the credit aggregate.
 */
class KeMpesaTest {
    private static final String ACCOUNT = "demo-ke-account-1";

    @Test
    void asyncB2cCompletesOnCallbackWithoutReleasingTheHold() {
        var mpesa = new MpesaB2cProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-ke-ack"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(mpesa)
                .policy(Fixtures.priority(Market.KE, true, Fixtures.candidate(mpesa.providerCode(), Market.KE, Fixtures.KE_WALLET, 0, 20)))
                .build();
        var wallet = new Destination.KenyanMpesaWallet(Fixtures.KE_WALLET, "demo-ke-msisdn-0001");
        var paybill = new Destination.KenyanPaybill(Fixtures.KE_WALLET, "demo-paybill-100", "demo-account-1");
        var till = new Destination.KenyanTill(Fixtures.KE_WALLET, "demo-till-100");
        assertTrue(platform.api().prepare(prepare(paybill, AMOUNT(11_000))).routeAvailable());
        assertTrue(platform.api().prepare(prepare(till, AMOUNT(12_000))).routeAvailable());

        var intent = platform.api().prepare(prepare(wallet, AMOUNT(15_000)));
        var pending = platform.api().confirm(confirm(intent.id(), "demo-ke-b2c"));
        assertEquals(TransferState.PENDING, pending.state());
        assertEquals(AttemptState.ACCEPTED, pending.attempts().getFirst().state());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(pending.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.post(pending.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.release(pending.id())));

        var completed = platform.callbacks().onOutboundCallback(
                mpesa.providerCode(),
                pending.providerReference(),
                new ProviderOutcome.Succeeded("demo-ke-result")
        );
        assertEquals(TransferState.COMPLETED, completed.state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(pending.id())));
        var duplicate = platform.callbacks().onOutboundCallback(
                mpesa.providerCode(),
                pending.providerReference(),
                new ProviderOutcome.Succeeded("demo-ke-result")
        );
        assertEquals(completed.id(), duplicate.id());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.post(pending.id())));
        assertEquals(1, mpesa.submitCount());
    }

    @Test
    void c2bAndStkPushDeduplicateOnProviderAndProviderRef() {
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .inboundProvider(new MpesaInboundAdapter())
                .account(Market.KE, ACCOUNT, new ResolvedAccount(
                        ACCOUNT,
                        "demo-ke-beneficiary",
                        new DestinationPolicy("PERSONAL", "demo-ke-owner", AcceptanceRequirement.NONE, ACCOUNT)
                ))
                .build();
        var payer = new Destination.KenyanMpesaWallet(Fixtures.KE_WALLET, "demo-ke-msisdn-0002");
        var first = platform.callbacks().onInbound(message(MpesaInboundAdapter.C2B, "demo-ke-ref-1", payer));
        var duplicate = platform.callbacks().onInbound(message(MpesaInboundAdapter.C2B, "demo-ke-ref-1", payer));
        var stk = platform.callbacks().onInbound(message(MpesaInboundAdapter.STK, "demo-ke-ref-2", payer));

        assertEquals(first.id(), duplicate.id());
        assertNotEquals(first.id(), stk.id());
        assertEquals(IncomingCreditState.CREDITED, first.state());
        assertEquals(IncomingCreditState.CREDITED, stk.state());
        assertEquals(MpesaInboundAdapter.C2B, first.method());
        assertEquals(MpesaInboundAdapter.STK, stk.method());
        assertEquals(2, platform.credits().all().size());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.credit(first.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.credit(stk.id())));
    }

    private static Money AMOUNT(long minor) {
        return new Money(minor, Market.KE.currency());
    }

    private static PrepareCommand prepare(Destination destination, Money amount) {
        return new PrepareCommand(Market.KE, "demo-caller", amount, destination, "MOBILE", Fixtures.stamp(Market.KE));
    }

    private static ConfirmCommand confirm(UUID intentId, String key) {
        return new ConfirmCommand(intentId, "demo-caller", new IdempotencyKey(key), TransferProfile.CUSTOMER, "demo-source-ke", Market.KE);
    }

    private static RawInboundMessage message(String method, String providerRef, Destination payer) {
        return new RawInboundMessage(
                MpesaInboundAdapter.CODE,
                Market.KE,
                method,
                providerRef,
                AMOUNT(9_500),
                payer,
                ACCOUNT,
                Fixtures.stamp(Market.KE),
                Fixtures.CLOCK.instant()
        );
    }
}
