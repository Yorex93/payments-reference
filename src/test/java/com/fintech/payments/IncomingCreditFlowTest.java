package com.fintech.payments;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.IngressConflictException;
import com.fintech.payments.inbound.app.RejectIncomingCreditCommand;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.eg.EgyptianInboundAdapter;
import com.fintech.payments.providers.ke.MpesaInboundAdapter;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.MapReturnStrategies;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the inbound flow: its events, where its money moves, and how it continues after a crash. */
class IncomingCreditFlowTest {
    private static final String TERMINAL = "demo-terminal";
    private static final String PERSONAL = "demo-personal";

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip")
            .scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .interceptor(crash)
            .provider(nip)
            .inboundProvider(new NgPosInboundAdapter())
            .inboundProvider(new EgyptianInboundAdapter())
            .inboundProvider(new MpesaInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, TERMINAL, account(TERMINAL, AcceptanceRequirement.MERCHANT_ACCEPTANCE))
            .account(Market.EG, PERSONAL, account(PERSONAL, AcceptanceRequirement.NONE))
            .account(Market.KE, PERSONAL, account(PERSONAL, AcceptanceRequirement.NONE))
            .build();

    /** The same reference for another payer is another payment, and one of the two would vanish. */
    @Test
    void aReferenceUsedForAnotherPayerIsRefused() {
        platform.callbacks().onInbound(from("0001112223"));

        assertThrows(IngressConflictException.class, () -> platform.callbacks().onInbound(from("0009998887")));
        platform.callbacks().onInbound(from("0001112223"));
        assertEquals(1, platform.credits().all().size());
    }

    private RawInboundMessage from(String payer) {
        return new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "demo-same-ref",
                new Money(5_000, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, payer), TERMINAL,
                Fixtures.stamp(Market.NG), clock.instant());
    }

    @Test
    void anAcceptedPosPaymentEmitsAnEventForEveryChange() {
        var credit = receivePos("demo-stream-1");
        platform.api().accept(credit.id(), credit.version(), "demo-merchant");

        assertStream(credit.id(), List.of("incoming_credit.received", "incoming_credit.screening_started",
                "incoming_credit.awaiting_acceptance", "incoming_credit.credited"));
    }

    @Test
    void aRejectedPosPaymentEmitsAnEventForEveryChange() {
        var credit = receivePos("demo-stream-2");
        platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT");

        assertStream(credit.id(), List.of("incoming_credit.received", "incoming_credit.screening_started",
                "incoming_credit.awaiting_acceptance", "incoming_credit.return_requested", "incoming_credit.return_requested", "incoming_credit.returned"));
    }

    @Test
    void theEventNamesTheMerchantWhoRejected() {
        var credit = receivePos("demo-actor");
        platform.rejectIncomingCredit().reject(
                new RejectIncomingCreditCommand(credit.id(), credit.version(), "DEMO_REJECT", "demo-cashier"));

        var last = platform.events().recorded().stream()
                .filter(recorded -> recorded.event().aggregateId().equals(credit.id())).toList().getLast();
        assertEquals(new Principal.Merchant("demo-cashier"), last.command().principal());
    }

    @Test
    void aReturnIsFundedFromEscrowBeforeItIsPaidOut() {
        var credit = receivePos("demo-fund");
        var returned = platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT").credit();

        var payout = platform.transfers().get(returned.creditReturn().returnTransferId());
        assertEquals(LedgerAccounts.returnOf(credit.id()), payout.sourceAccountId());
        var keys = platform.ledger().receipts().stream().map(PostingReceipt::idempotencyKey).toList();
        assertTrue(keys.indexOf(LedgerKeys.fundReturn(credit.id())) < keys.indexOf(LedgerKeys.hold(payout.id())), keys.toString());
    }

    @Test
    void aSchemeReturnLeavesTheReturnAccount() {
        var credit = receive(EgyptianInboundAdapter.CODE, Market.EG, EgyptianInboundAdapter.INSTANT, "demo-eg",
                new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"), PERSONAL);
        platform.api().requestReturn(credit.id(), credit.version(), "DEMO_RETURN");

        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
    }

    @Test
    void aReturnTheCustomerCannotFundFailsAndPaysNobody() {
        var credit = receive(EgyptianInboundAdapter.CODE, Market.EG, EgyptianInboundAdapter.INSTANT, "demo-spent",
                new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"), PERSONAL);
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");

        var result = platform.api().requestReturn(credit.id(), credit.version(), "DEMO_RETURN").credit();

        assertEquals(CreditReturnState.FAILED, result.creditReturn().state());
        assertTrue(!Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
    }

    @Test
    void aMarketWithoutReturnsStopsTheStart() {
        assertThrows(IllegalArgumentException.class, () -> new MapReturnStrategies(Map.of(), Duration.ofSeconds(1)));
    }

    @Test
    void aStaleDecisionChangesNothing() {
        var credit = receivePos("demo-stale");
        platform.api().accept(credit.id(), credit.version(), "demo-merchant");

        assertInstanceOf(DecisionResult.Unchanged.class,
                platform.api().reject(credit.id(), credit.version(), "DEMO_LATE"));
    }

    @Test
    void aCrashAfterReceivingContinuesToEscrow() {
        crash.after("ReceiveCredit");
        assertThrows(CrashAfter.Crash.class, () -> receivePos("demo-crash-1"));
        assertEquals(IncomingCreditState.SCREENING, only().state());

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();

        assertEquals(IncomingCreditState.AWAITING_ACCEPTANCE, only().state());
        assertEquals(1, platform.terminals().notices().size());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.escrow(only().id())));
    }

    @Test
    void aCrashAfterTheRejectionStillPaysTheCustomerBackOnce() {
        var credit = receivePos("demo-crash-2");
        crash.after("BeginReturn");
        assertThrows(CrashAfter.Crash.class, () -> platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT"));

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();
        platform.scheduler().resumeStuckCredits();

        assertEquals(IncomingCreditState.RETURNED, only().state());
        assertEquals(1, nip.submitCount());
    }

    @Test
    void aRecentCreditIsLeftToTheWorkerThatHasIt() {
        crash.after("ReceiveCredit");
        assertThrows(CrashAfter.Crash.class, () -> receivePos("demo-crash-3"));

        platform.scheduler().resumeStuckCredits();

        assertEquals(IncomingCreditState.SCREENING, only().state());
    }

    @Test
    void aCreditWhoseAccountWasNotFoundContinuesOnceItIs() {
        var received = receiveFor("demo-late");
        assertEquals(IncomingCreditState.RECEIVED, received.state());

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();
        assertEquals(received.version(), only().version(), "still nobody's: it must stay uncredited and unchanged");

        platform.directory().bind(Market.EG, "demo-late", account("demo-late", AcceptanceRequirement.NONE));
        platform.scheduler().resumeStuckCredits();
        platform.scheduler().resumeStuckCredits();

        assertEquals(IncomingCreditState.CREDITED, only().state());
        assertEquals(1, platform.ledger().invocationCount(LedgerKeys.settle(received.id())));
        assertEquals(0, platform.ledger().invocationCount(LedgerKeys.credit(received.id())), "it is in suspense already");
        assertStream(received.id(), List.of("incoming_credit.received", "incoming_credit.unmatched", "incoming_credit.screening_started",
                "incoming_credit.credited"));
    }

    private IncomingCredit receiveFor(String account) {
        return receive(EgyptianInboundAdapter.CODE, Market.EG, EgyptianInboundAdapter.INSTANT, "demo-ref-" + account,
                new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"), account);
    }

    private IncomingCredit only() {
        assertEquals(1, platform.credits().all().size());
        return platform.credits().all().getFirst();
    }

    private void assertStream(UUID creditId, List<String> types) {
        var events = platform.events().all().stream().filter(event -> event.aggregateId().equals(creditId)).toList();
        assertEquals(types, events.stream().map(DomainEvent::type).toList());
        assertEquals(LongStream.range(0, types.size()).boxed().toList(),
                events.stream().map(DomainEvent::aggregateVersion).toList());
    }

    private IncomingCredit receivePos(String ref) {
        return receive(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, ref,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), TERMINAL);
    }

    private IncomingCredit receive(String provider, Market market, String method, String ref, Destination payer, String account) {
        return platform.callbacks().onInbound(new RawInboundMessage(provider, market, method, ref,
                new Money(75_000, market.currency()), payer, account, Fixtures.stamp(market), clock.instant()));
    }

    private static ResolvedAccount account(String ref, AcceptanceRequirement acceptance) {
        return new ResolvedAccount(ref, "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }
}
