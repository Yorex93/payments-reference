package com.fintech.payments;

import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.providers.eg.EgyptianInboundAdapter;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Money that screening stops waits in suspense until a named person decides. */
class HeldCreditTest {
    private final TestClock clock = new TestClock();
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(nip)
            .inboundProvider(new NgPosInboundAdapter())
            .inboundProvider(new EgyptianInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, "terminal", account(AcceptanceRequirement.MERCHANT_ACCEPTANCE))
            .account(Market.EG, "personal", account(AcceptanceRequirement.NONE))
            .build();

    @ParameterizedTest
    @CsvSource({"BLOCK,BLOCKED", "CHALLENGE,IN_REVIEW"})
    void stoppedMoneyIsInSuspenseAndStaysThere(ScreeningAdvice advice, IncomingCreditState expected) {
        var held = receive(Market.EG, advice);
        assertEquals(expected, held.state());
        assertTrue(platform.ledger().applied(LedgerKeys.escrow(held.id())));

        clock.advance(Duration.ofDays(30));
        platform.scheduler().resumeStuckCredits();

        assertEquals(held, stored(held), "nobody decided, so nothing may move");
        assertFalse(platform.ledger().applied(LedgerKeys.credit(held.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.fundReturn(held.id())));
    }

    @ParameterizedTest
    @EnumSource(value = ScreeningAdvice.class, names = {"BLOCK", "CHALLENGE"})
    void aReleasedCreditIsPaidOutOfSuspenseOnce(ScreeningAdvice advice) {
        var held = receive(Market.EG, advice);

        var released = applied(platform.staffCredits().release(decision(held)));

        assertEquals(IncomingCreditState.CREDITED, released.state());
        assertEquals("SETTLE", platform.ledger().find(LedgerKeys.settle(held.id())).orElseThrow().operation());
        assertFalse(platform.ledger().applied(LedgerKeys.credit(held.id())), "that would pay a second time, from outside");
        var last = platform.events().recorded().getLast();
        assertEquals(new Principal.Staff("demo-officer"), last.command().principal());
        assertTrue(platform.events().all().stream().anyMatch(event -> event.type().equals("incoming_credit.hold_cleared")));
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().release(decision(held)));
    }

    @Test
    void aReleasedCreditCanStillBeReturnedByTheCustomer() {
        var released = applied(platform.staffCredits().release(decision(receive(Market.EG, ScreeningAdvice.BLOCK))));
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");

        platform.api().requestReturn(released.id(), released.version(), "DEMO_RETURN");

        assertFalse(platform.ledger().applied(LedgerKeys.fundReturn(released.id())), "it must come from the customer, not from suspense");
    }

    @Test
    void aReleasedPosPaymentStillNeedsTheMerchant() {
        var held = receive(Market.NG, ScreeningAdvice.CHALLENGE);

        var waiting = applied(platform.staffCredits().release(decision(held)));

        assertEquals(IncomingCreditState.AWAITING_ACCEPTANCE, waiting.state());
        assertEquals(clock.instant().plus(PaymentsComposition.DEMO_ACCEPTANCE_WINDOW), waiting.acceptanceDeadline());
        assertEquals(1, platform.terminals().notices().size());
        assertEquals(IncomingCreditState.CREDITED,
                platform.api().accept(waiting.id(), waiting.version(), "demo-merchant").credit().state());
    }

    @Test
    void aBlockedCreditGoesBackFromSuspenseWhenStaffSaySo() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
        var held = receive(Market.NG, ScreeningAdvice.BLOCK);

        var returned = applied(platform.staffCredits().giveBack(decision(held)));

        assertEquals(IncomingCreditState.RETURNED, returned.state());
        assertEquals("DEMO_REASON", returned.creditReturn().reason());
        assertFalse(platform.ledger().applied(LedgerKeys.settle(held.id())));
        assertEquals(1, nip.submitCount());
    }

    @Test
    void onlyHeldCreditsCanBeReleasedAndStaffMustSayWhoTheyAre() {
        var credited = receive(Market.EG, ScreeningAdvice.ALLOW);

        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().release(decision(credited)));
        assertThrows(IllegalArgumentException.class,
                () -> new StaffDecisionCommand(credited.id(), credited.version(), " ", "DEMO_REASON"));
    }

    @Test
    void aDecisionIsOverdueAfterADay() {
        var held = receive(Market.EG, ScreeningAdvice.CHALLENGE);
        clock.advance(Duration.ofHours(23));
        assertEquals(List.of(new CreditAttention(held.id(), held.version(), CreditAttention.Reason.IN_REVIEW, held.updatedAt(), false)),
                platform.staffCredits().attention(10));
        assertEquals(Map.of(), platform.scheduler().overdueCredits());

        clock.advance(Duration.ofHours(1));
        assertEquals(Map.of(CreditAttention.Reason.IN_REVIEW, 1L), platform.scheduler().overdueCredits());

        platform.staffCredits().release(decision(held));
        clock.advance(Duration.ofDays(2));
        assertEquals(Map.of(), platform.scheduler().overdueCredits());
    }

    @Test
    void aCreditForAnAccountNobodyHasIsOverdueToo() {
        receive(Market.EG, ScreeningAdvice.ALLOW, "nobody");
        clock.advance(Duration.ofDays(1));

        assertEquals(Map.of(CreditAttention.Reason.NO_ACCOUNT, 1L), platform.scheduler().overdueCredits());
    }

    @Test
    void moneyForAnAccountNobodyHasIsInSuspenseAndCanGoBack() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
        var unmatched = receive(Market.NG, ScreeningAdvice.ALLOW, "nobody");
        assertEquals(IncomingCreditState.RECEIVED, unmatched.state());
        assertTrue(platform.ledger().applied(LedgerKeys.escrow(unmatched.id())));
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().release(decision(unmatched)), "there is nobody to pay");

        var returned = applied(platform.staffCredits().giveBack(decision(unmatched)));

        assertEquals(IncomingCreditState.RETURNED, returned.state());
        assertFalse(platform.ledger().applied(LedgerKeys.credit(unmatched.id())), "it came from suspense");
        assertEquals(1, nip.submitCount());
    }

    @Test
    void aCreditMatchedLateIsReturnedFromItsOwnerAndNotFromSuspense() {
        var unmatched = receive(Market.EG, ScreeningAdvice.ALLOW, "late");
        platform.directory().bind(Market.EG, "late", account(AcceptanceRequirement.NONE));
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();
        var credited = stored(unmatched);
        assertEquals(IncomingCreditState.CREDITED, credited.state());
        assertTrue(platform.ledger().applied(LedgerKeys.settle(credited.id())));
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");

        platform.api().requestReturn(credited.id(), credited.version(), "DEMO_RETURN");

        assertFalse(platform.ledger().applied(LedgerKeys.fundReturn(credited.id())), "suspense is empty by now");
    }

    private IncomingCredit receive(Market market, ScreeningAdvice advice) {
        return receive(market, advice, market == Market.NG ? "terminal" : "personal");
    }

    private IncomingCredit receive(Market market, ScreeningAdvice advice, String account) {
        platform.screening().setInbound(advice);
        var nigeria = market == Market.NG;
        return platform.callbacks().onInbound(new RawInboundMessage(
                nigeria ? NgPosInboundAdapter.CODE : EgyptianInboundAdapter.CODE, market,
                nigeria ? NgPosInboundAdapter.METHOD : EgyptianInboundAdapter.INSTANT, "demo-ref",
                new Money(75_000, market.currency()),
                nigeria ? new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223")
                        : new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"),
                account, Fixtures.stamp(market), clock.instant()));
    }

    private IncomingCredit stored(IncomingCredit credit) {
        return platform.credits().get(credit.id());
    }

    private static IncomingCredit applied(DecisionResult result) {
        return assertInstanceOf(DecisionResult.Applied.class, result, result::toString).credit();
    }

    private static StaffDecisionCommand decision(IncomingCredit credit) {
        return new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "DEMO_REASON");
    }

    private static ResolvedAccount account(AcceptanceRequirement acceptance) {
        return new ResolvedAccount("demo", "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }
}
