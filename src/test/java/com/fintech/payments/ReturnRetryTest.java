package com.fintech.payments;

import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.ResolveReturnCommand;
import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.eg.EgyptianInboundAdapter;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReturnInstruction;
import com.fintech.payments.providers.spi.ReturnResult;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A return that definitely failed is tried again. One that may have been paid never is. */
class ReturnRetryTest {
    private static final ProviderOutcome DECLINED = new ProviderOutcome.Failed(false, "DECLINED");

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final Pause pause = new Pause();
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final ScriptedScheme scheme = new ScriptedScheme();
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .interceptor(crash).interceptor(pause)
            .provider(nip)
            .strategy(scheme)
            .inboundProvider(new NgPosInboundAdapter())
            .inboundProvider(new EgyptianInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, "terminal", account(AcceptanceRequirement.MERCHANT_ACCEPTANCE))
            .account(Market.EG, "personal", account(AcceptanceRequirement.NONE))
            .build();

    @Test
    void aFailedPayoutIsRetriedWithANewTransferFromTheSameMoney() {
        nip.scriptSubmit(DECLINED).scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var failed = reject();
        assertEquals(CreditReturnState.FAILED, failed.creditReturn().state());
        assertEquals(clock.instant().plus(Duration.ofMinutes(15)), failed.creditReturn().retryAt());

        after(Duration.ofMinutes(14));
        assertEquals(failed, stored(failed));
        after(Duration.ofMinutes(1));

        assertEquals(IncomingCreditState.RETURNED, stored(failed).state());
        assertEquals(2, stored(failed).creditReturn().attempts());
        assertEquals(1, platform.ledger().receipts().stream()
                .filter(receipt -> receipt.idempotencyKey().equals(LedgerKeys.fundReturn(failed.id()))).count());
        assertEquals(1, platform.transfers().all().stream().map(Transfer::state).filter(TransferState.COMPLETED::equals).count());
        after(Duration.ofDays(3));
        assertEquals(2, nip.submitCount());
    }

    @Test
    void afterFiveAttemptsItWaitsForStaffWithTheMoneyStillSetAside() {
        for (var attempt = 1; attempt <= 5; attempt++) {
            nip.scriptSubmit(DECLINED);
        }
        var credit = reject();
        for (var hour = 0; hour < 24; hour++) {
            after(Duration.ofHours(1));
        }
        after(Duration.ofMinutes(5));

        assertEquals(5, nip.submitCount());
        assertEquals(5, stored(credit).creditReturn().attempts());
        assertNull(stored(credit).creditReturn().retryAt());
        assertFalse(platform.ledger().applied(LedgerKeys.settle(credit.id())), "the merchant refused it");
        assertEquals(Map.of(CreditAttention.Reason.RETURN_FAILED, 1L), platform.scheduler().overdueCredits());

        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var retried = platform.staffCredits().retryReturn(decision(stored(credit)));
        assertEquals(IncomingCreditState.RETURNED, retried.credit().state());
        assertEquals(Map.of(), platform.scheduler().overdueCredits());
    }

    @Test
    void aReturnThatTurnsOutToBePaidIsNotSentAgain() {
        nip.scriptSubmit(DECLINED).scriptSubmit(new ProviderOutcome.Succeeded("demo-second-payout"));
        var credit = reject();
        var payout = platform.transfers().all().getFirst();
        platform.callbacks().onOutboundCallback(nip.providerCode(), payout.providerReference(), new ProviderOutcome.Succeeded("demo-late"));

        after(Duration.ofMinutes(15));
        after(Duration.ofDays(1));

        assertEquals(1, nip.submitCount());
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().retryReturn(decision(stored(credit))));
    }

    @Test
    void aReturnFinishesOnceStaffConfirmItsDisputedPayout() {
        nip.scriptSubmit(DECLINED);
        var credit = reject();
        var payout = platform.transfers().all().getFirst();
        platform.callbacks().onOutboundCallback(nip.providerCode(), payout.providerReference(), new ProviderOutcome.Succeeded("demo-late"));
        after(Duration.ofMinutes(15));
        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());

        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                payout.id(), payout.attempts().getFirst().id(), "demo-officer", true, "demo-evidence"));
        after(Duration.ofMinutes(5));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit), "the payout's own hold was given back");
        assertEquals(0, platform.ledger().balance(LedgerAccounts.lossOn(payout.id())), "it was the customer's money, not ours");
        assertEquals(1, nip.submitCount());
    }

    @Test
    void aFailedReturnIsFinishedAsSoonAsStaffFindItsPayoutPaid() {
        nip.scriptSubmit(DECLINED).scriptSubmit(new ProviderOutcome.Succeeded("demo-second-payout"));
        var credit = reject();
        var payout = platform.transfers().all().getFirst();
        platform.callbacks().onOutboundCallback(nip.providerCode(), payout.providerReference(), new ProviderOutcome.Succeeded("demo-late"));
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                payout.id(), payout.attempts().getFirst().id(), "demo-officer", true, "demo-evidence"));
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());

        after(Duration.ofMinutes(15));

        assertEquals(1, nip.submitCount());
    }

    @Test
    void aCrashDuringARetryDoesNotPayTwice() {
        nip.scriptSubmit(DECLINED).scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var credit = reject();
        crash.after("RetryReturn");
        after(Duration.ofMinutes(15));
        assertEquals(CreditReturnState.FUNDING, stored(credit).creditReturn().state());

        after(Duration.ofMinutes(5));
        after(Duration.ofMinutes(5));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(2, nip.submitCount());
    }

    @Test
    void aFailedPayoutIsNotOverUntilItsMoneyIsBack() {
        nip.scriptSubmit(DECLINED).scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var waiting = receive(Market.NG);
        crash.after("FailTransfer");
        assertThrows(CrashAfter.Crash.class, () -> platform.api().reject(waiting.id(), waiting.version(), "DEMO_REJECT"));

        after(Duration.ofMinutes(5));
        assertEquals(CreditReturnState.UNKNOWN, stored(waiting).creditReturn().state());

        platform.scheduler().resumeStuckTransfers();
        after(Duration.ofMinutes(5));
        assertEquals(CreditReturnState.FAILED, stored(waiting).creditReturn().state());
        after(Duration.ofMinutes(15));
        assertEquals(IncomingCreditState.RETURNED, stored(waiting).state());
    }

    @Test
    void aLateAnswerToAnEarlierAttemptDoesNotAllowAnother() {
        scheme.answers.add(new ProviderOutcome.Unknown("TIMEOUT")); // the second attempt, sent while the first still hangs
        scheme.answers.add(DECLINED);
        var received = receive(Market.EG);
        scheme.beforeAnswering = () -> {
            scheme.beforeAnswering = () -> { };
            clock.advance(Duration.ofMinutes(5));
            platform.staffCredits().resolveReturn(resolution(stored(received), false));
            after(Duration.ofMinutes(15));
        };

        platform.api().requestReturn(received.id(), received.version(), "DEMO_RETURN");
        after(Duration.ofDays(2));

        assertEquals(CreditReturnState.UNKNOWN, stored(received).creditReturn().state());
        assertEquals(2, scheme.sent);
    }

    @Test
    void aVagueAnswerDoesNotReopenAReturnThatStaffHaveSettled() {
        scheme.answers.add(new ProviderOutcome.Unknown("TIMEOUT"));
        var received = receive(Market.EG);
        scheme.beforeAnswering = () -> {
            clock.advance(Duration.ofMinutes(5));
            platform.staffCredits().resolveReturn(resolution(stored(received), false));
        };

        platform.api().requestReturn(received.id(), received.version(), "DEMO_RETURN");

        assertEquals(CreditReturnState.FAILED, stored(received).creditReturn().state());
    }

    @Test
    void anUnknownPayoutIsNeverRetried() {
        nip.scriptSubmit(new ProviderOutcome.Unknown("TIMEOUT"));
        var credit = reject();

        after(Duration.ofDays(2));

        assertEquals(1, nip.submitCount());
        assertEquals(1, platform.transfers().all().size());
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().retryReturn(decision(stored(credit))));
        assertEquals(Map.of(CreditAttention.Reason.RETURN_UNCLEAR, 1L), platform.scheduler().overdueCredits());
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().resolveReturn(resolution(stored(credit), false)),
                "the payout itself knows, so nobody may overrule it");
    }

    @Test
    void aReturnTheCustomerCannotFundGoesStraightToStaff() {
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");
        var credit = requestReturn();

        after(Duration.ofDays(1));

        assertEquals(1, stored(credit).creditReturn().attempts());
        assertEquals(0, scheme.sent);
        assertEquals(Map.of(CreditAttention.Reason.RETURN_FAILED, 1L), platform.scheduler().overdueCredits());
    }

    /** Without this it would wait for a retry that can never work. */
    @Test
    void staffCanGiveUpAReturnTheCustomerCannotFund() {
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");
        var credit = requestReturn();

        assertInstanceOf(DecisionResult.Applied.class, platform.staffCredits().cancelReturn(decision(stored(credit))));

        assertEquals(IncomingCreditState.CREDITED, stored(credit).state());
        assertEquals(CreditReturnState.CANCELLED, stored(credit).creditReturn().state());
        after(Duration.ofDays(1));
        assertEquals(Map.of(), platform.scheduler().overdueCredits());

        platform.ledger().allowDebits("demo-beneficiary");
        scheme.answers.add(new ProviderOutcome.Succeeded("demo-scheme"));
        platform.staffCredits().giveBack(decision(stored(credit)));
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state(), "a later request starts again");
    }

    @Test
    void aReturnIsGivenUpOnlyAsItWasSeenAndOnlyOnce() {
        platform.ledger().refuseDebits("demo-beneficiary", "INSUFFICIENT_FUNDS");
        var credit = requestReturn();
        var seen = stored(credit);
        var outdated = new StaffDecisionCommand(seen.id(), seen.version() - 1, "demo-officer", "DEMO");
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().cancelReturn(outdated));

        crash.after("RetryReturn");
        assertThrows(CrashAfter.Crash.class, () -> platform.staffCredits().retryReturn(decision(seen)));
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().cancelReturn(decision(stored(credit))), "it is being sent");
        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
    }

    @Test
    void aReturnWhoseMoneyIsSetAsideCannotBeGivenUp() {
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        var credit = receive(Market.NG);
        platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT");
        assertEquals(CreditReturnState.FAILED, stored(credit).creditReturn().state());

        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().cancelReturn(decision(stored(credit))));

        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
    }

    /** The same for money that was credited first: once it has been taken back, the customer does not have it to keep. */
    @Test
    void aReturnWhoseMoneyWasTakenBackFromTheCustomerCannotBeGivenUp() {
        scheme.answers.add(DECLINED);
        var credit = requestReturn();
        assertEquals(CreditReturnState.FAILED, stored(credit).creditReturn().state());
        assertTrue(platform.ledger().applied(LedgerKeys.fundReturn(credit.id())));
        assertEquals("demo-beneficiary", stored(credit).creditedAccount());

        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().cancelReturn(decision(stored(credit))));

        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
    }

    @Test
    void aSchemeReturnThatWasNeverSentIsContinuedWithoutAPerson() {
        crash.after("BeginReturn");
        var received = receive(Market.EG);
        assertThrows(CrashAfter.Crash.class, () -> platform.api().requestReturn(received.id(), received.version(), "DEMO_RETURN"));
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().resolveReturn(resolution(stored(received), true)));

        scheme.answers.add(new ProviderOutcome.Succeeded("demo-scheme"));
        after(Duration.ofMinutes(5));

        assertEquals(1, scheme.sent);
        assertEquals(IncomingCreditState.RETURNED, stored(received).state());
    }

    @Test
    void twoWorkersWithTheSameUnsentReturnSendItOnce() {
        scheme.answers.add(new ProviderOutcome.Succeeded("demo-scheme"));
        pause.before = "StartReturn";
        pause.meanwhile = () -> after(Duration.ofMinutes(5));
        var received = receive(Market.EG);

        platform.api().requestReturn(received.id(), received.version(), "DEMO_RETURN");

        assertEquals(1, scheme.sent);
        assertEquals(IncomingCreditState.RETURNED, stored(received).state());
    }

    @Test
    void anInterruptedSchemeReturnRaisesAnAlertAndIsNotSentAgain() {
        crash.after("StartReturn");
        var received = receive(Market.EG);
        assertThrows(CrashAfter.Crash.class, () -> platform.api().requestReturn(received.id(), received.version(), "DEMO_RETURN"));
        assertEquals(Map.of(), platform.scheduler().overdueCredits(), "a worker may still be on it");
        assertInstanceOf(DecisionResult.Unchanged.class, platform.staffCredits().resolveReturn(resolution(stored(received), false)));

        after(Duration.ofMinutes(5));

        assertEquals(0, scheme.sent);
        assertEquals(Map.of(CreditAttention.Reason.RETURN_UNCLEAR, 1L), platform.scheduler().overdueCredits());

        scheme.answers.add(new ProviderOutcome.Succeeded("demo-scheme"));
        platform.staffCredits().resolveReturn(resolution(stored(received), false));
        after(Duration.ofMinutes(15));
        assertEquals(1, scheme.sent);
        assertEquals(IncomingCreditState.RETURNED, stored(received).state());
        assertEquals(Map.of(), platform.scheduler().overdueCredits());
    }

    @Test
    void staffCanRecordThatAnUnclearSchemeReturnWasPaid() {
        scheme.answers.add(new ProviderOutcome.Unknown("TIMEOUT"));
        var credit = requestReturn();
        after(Duration.ofMinutes(5));

        platform.staffCredits().resolveReturn(resolution(stored(credit), true));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals("demo-evidence", stored(credit).creditReturn().providerRef());
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
        after(Duration.ofDays(1));
        assertEquals(1, scheme.sent);
    }

    private void after(Duration time) {
        clock.advance(time);
        platform.scheduler().resumeStuckCredits();
    }

    private IncomingCredit reject() {
        var waiting = receive(Market.NG);
        return platform.api().reject(waiting.id(), waiting.version(), "DEMO_REJECT").credit();
    }

    private IncomingCredit requestReturn() {
        var credit = receive(Market.EG);
        return platform.api().requestReturn(credit.id(), credit.version(), "DEMO_RETURN").credit();
    }

    private IncomingCredit receive(Market market) {
        var nigeria = market == Market.NG;
        return platform.callbacks().onInbound(new RawInboundMessage(
                nigeria ? NgPosInboundAdapter.CODE : EgyptianInboundAdapter.CODE, market,
                nigeria ? NgPosInboundAdapter.METHOD : EgyptianInboundAdapter.INSTANT, "demo-ref",
                new Money(75_000, market.currency()),
                nigeria ? new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223")
                        : new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"),
                nigeria ? "terminal" : "personal", Fixtures.stamp(market), clock.instant()));
    }

    private IncomingCredit stored(IncomingCredit credit) {
        return platform.credits().get(credit.id());
    }

    private static StaffDecisionCommand decision(IncomingCredit credit) {
        return new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "DEMO_REASON");
    }

    private static ResolveReturnCommand resolution(IncomingCredit credit, boolean paid) {
        return new ResolveReturnCommand(credit.id(), credit.version(), "demo-officer", paid, "demo-evidence");
    }

    private static ResolvedAccount account(AcceptanceRequirement acceptance) {
        return new ResolvedAccount("demo", "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }

    /** A scheme that cannot tell a repeat from a new return. */
    private static final class ScriptedScheme implements ReturnStrategy {
        private final Deque<ProviderOutcome> answers = new ArrayDeque<>();
        private int sent;
        private Runnable beforeAnswering = () -> { };

        @Override
        public Market market() {
            return Market.EG;
        }

        @Override
        public ReturnResult execute(ReturnInstruction instruction) {
            assertEquals(LedgerAccounts.returnOf(instruction.creditId()), instruction.sourceAccountRef());
            sent++;
            beforeAnswering.run();
            return new ReturnResult("DEMO_SCHEME", null, "DEMO-RETURN", answers.remove());
        }
    }
}
