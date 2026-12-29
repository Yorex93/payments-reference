package com.fintech.payments;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.ResolveReturnCommand;
import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.TransferAttention.Reason;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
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
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A provider changes its answer after the money was dealt with. Nobody is paid twice unseen, and no loss stays unbooked. */
class ContradictoryAnswerTest {
    private static final ProviderOutcome REVERSED = new ProviderOutcome.Failed(false, "REVERSED");
    private static final ProviderOutcome DECLINED = new ProviderOutcome.Failed(false, "DECLINED");
    private static final ProviderOutcome PAID = new ProviderOutcome.Succeeded("demo-paid");

    private final TestClock clock = new TestClock();
    private final Pause pause = new Pause();
    private final CrashAfter crash = new CrashAfter();
    private final SyncNipProvider first = new SyncNipProvider("demo-ng-first");
    private final SyncNipProvider second = new SyncNipProvider("demo-ng-second");
    private final Scheme scheme = new Scheme();
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock).interceptor(pause).interceptor(crash).provider(first).provider(second).strategy(scheme)
            .inboundProvider(new NgPosInboundAdapter()).inboundProvider(new EgyptianInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true,
                    Fixtures.candidate("demo-ng-first", Market.NG, Fixtures.NG_BANK, 0, 10),
                    Fixtures.candidate("demo-ng-second", Market.NG, Fixtures.NG_BANK, 1, 10)))
            .account(Market.NG, "terminal", account(AcceptanceRequirement.MERCHANT_ACCEPTANCE))
            .account(Market.EG, "personal", account(AcceptanceRequirement.NONE))
            .build();

    @Test
    void anOlderPayoutInDisputeStopsTheNextOne() {
        var credit = returnThatFailedTwice();
        var oldest = payouts().getFirst();
        callback(first, oldest, PAID);

        after(Duration.ofDays(1));
        assertEquals(2, first.submitCount(), "it may have been paid already");

        resolve(oldest, true);
        after(Duration.ofDays(1));
        assertEquals(2, first.submitCount());
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
        assertEquals(0, losses(oldest), "it was the return, and so the customer's money");
    }

    @Test
    void anOlderPayoutThatStaffFoundPaidIsTheReturn() {
        var credit = returnThatFailedTwice();
        var oldest = payouts().getFirst();
        callback(first, oldest, PAID);
        resolve(oldest, true);

        after(Duration.ofDays(1));

        assertEquals(2, first.submitCount());
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
    }

    @Test
    void anOlderPayoutThatWasNotPaidAfterAllLetsTheReturnGoOn() {
        var credit = returnThatFailedTwice();
        var oldest = payouts().getFirst();
        callback(first, oldest, PAID);
        resolve(oldest, false);
        first.scriptSubmit(PAID);

        after(Duration.ofHours(1));

        assertEquals(3, first.submitCount());
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
    }

    @Test
    void aReturnPaidByTwoProvidersIsOurLossOnce() {
        first.scriptSubmit(DECLINED);
        second.scriptSubmit(PAID);
        var credit = reject();
        var payout = payouts().getFirst();
        callback(first, payout, PAID);

        resolve(payout, true);

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(1, losses(payout));
        assertFalse(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit), "the other provider's payment was the return");
    }

    @Test
    void aReturnPaidByTwoPayoutsIsOurLossWhicheverIsKnownFirst() {
        for (var olderKnownFirst : new boolean[]{true, false}) {
            bothDecline();
            var credit = reject();
            var older = payouts().getLast();
            first.scriptSubmit(new ProviderOutcome.Accepted("demo-later"));
            after(Duration.ofMinutes(15));
            var newer = payouts().getLast();
            callback(first, older, PAID);

            if (olderKnownFirst) {
                resolve(older, true);
                assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state(), "the newer payout is still on its way");
                callback(first, newer, PAID);
                after(Duration.ofMinutes(5));
            } else {
                callback(first, newer, PAID);
                after(Duration.ofMinutes(5));
                resolve(older, true);
            }

            assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
            assertEquals(1, losses(older), "older known first: " + olderKnownFirst);
            assertFalse(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
        }
    }

    /** Recovery looks between the dispute and the decision. It must not forget the payout that is on its way. */
    @Test
    void aDisputedOlderPayoutDoesNotHideTheOneOnItsWay() {
        bothDecline();
        var credit = reject();
        var older = payouts().getFirst();
        first.scriptSubmit(new ProviderOutcome.Accepted("demo-later"));
        after(Duration.ofMinutes(15));
        var newer = payouts().getLast();
        callback(first, older, PAID);
        after(Duration.ofMinutes(5));

        resolve(older, true);
        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
        callback(first, newer, PAID);
        after(Duration.ofMinutes(5));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(1, losses(older), "the payer was paid twice");
        assertEquals(0, platform.workers().backlog().messages());
        assertEquals(0, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())));
    }

    /** The process dies after the payout failed and before its credit hears of it. Then staff find that it was paid. */
    @Test
    void aPayoutFoundPaidBeforeItsCreditKnewOfItIsTheReturn() {
        bothDecline();
        var credit = receive(Market.NG);
        crash.after("ReleaseFunds");
        assertThrows(CrashAfter.Crash.class, () -> platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT"));
        var payout = payouts().getFirst();
        callback(first, payout, PAID);
        resolve(payout, true);

        after(Duration.ofMinutes(5));
        after(Duration.ofMinutes(5));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(0, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())));
        assertEquals(0, losses(payout));
    }

    /** Failed, then paid, then failed again, with staff agreeing each time. */
    @Test
    void aReturnFoundPaidAndThenNotIsOpenAgain() {
        bothDecline();
        var credit = reject();
        var payout = payouts().getFirst();
        callback(first, payout, PAID);
        resolve(payout, true);
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());

        callback(first, payout, REVERSED);
        assertEquals(Map.of(Reason.FAILED_AFTER_PAID, 1L), platform.scheduler().overdueTransfers());
        resolve(payout, false);

        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
        assertEquals(75_000, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())), "there to be sent again");

        callback(first, payout, PAID);
        resolve(payout, true);
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(0, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())));
    }

    @Test
    void aLossIsTakenBackAsOftenAsItTurnsOutToBeNone() {
        bothDecline();
        var transfer = pay();
        for (var round = 1; round <= 3; round++) {
            callback(first, transfer, PAID);
            resolve(transfer, true);
            assertEquals(1, losses(transfer), "round " + round);
            callback(first, transfer, REVERSED);
            resolve(transfer, false);
            assertEquals(0, losses(transfer), "round " + round);
        }
    }

    @Test
    void anOlderPayoutThatWasPaidAndThenNotIsForgottenWhileTheNewerOneIsOpen() {
        bothDecline();
        var credit = reject();
        var older = payouts().getFirst();
        first.scriptSubmit(new ProviderOutcome.Accepted("demo-later"));
        second.scriptSubmit(DECLINED);
        after(Duration.ofMinutes(15));
        var newer = payouts().getLast();
        callback(first, older, PAID);
        resolve(older, true);
        callback(first, older, REVERSED);
        resolve(older, false);
        assertEquals(List.of(), stored(credit).creditReturn().payouts().in(ReturnPayouts.State.PAID));

        callback(first, newer, DECLINED);
        after(Duration.ofMinutes(5));
        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state(), "nobody has paid it");
        first.scriptSubmit(PAID);
        after(Duration.ofHours(1));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(3, payouts().size());
        assertEquals(0, losses(older));
        assertEquals(0, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())));
    }

    @Test
    void aSecondPaymentOfAReturnThatWasNoneIsNoLoss() {
        bothDecline();
        var credit = reject();
        var older = payouts().getFirst();
        first.scriptSubmit(PAID);
        after(Duration.ofMinutes(15));
        var counted = stored(credit).creditReturn().returnTransferId();
        callback(first, older, PAID);
        resolve(older, true);
        assertEquals(1, losses(older));

        callback(first, older, REVERSED);
        resolve(older, false);

        assertEquals(0, losses(older));
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(counted, stored(credit).creditReturn().returnTransferId());
    }

    /** Neither payout went through its own hold, so the money of the return left once and must not leave again. */
    @Test
    void anotherPaidPayoutTakesThePlaceOfTheOneThatCounted() {
        bothDecline();
        bothDecline();
        var credit = reject();
        after(Duration.ofMinutes(15));
        var older = payouts().getFirst();
        var newer = payouts().getLast();
        for (var payout : List.of(older, newer)) {
            callback(first, payout, PAID);
            resolve(payout, true);
        }
        assertEquals(older.id(), stored(credit).creditReturn().returnTransferId());
        assertEquals(1, losses(newer));

        callback(first, older, REVERSED);
        resolve(older, false);

        assertEquals(newer.id(), stored(credit).creditReturn().returnTransferId());
        assertEquals(0, losses(newer));
        assertEquals(0, platform.ledger().balance(LedgerAccounts.returnOf(credit.id())));
        assertEquals(0, platform.workers().backlog().messages());
    }

    private long losses(Transfer transfer) {
        return -platform.ledger().balance(LedgerAccounts.lossOn(transfer.id())) / transfer.amount().amountMinor();
    }

    @Test
    void anOlderPaidPayoutIsTheReturnOnceTheNewerOneHasFailed() {
        bothDecline();
        var credit = reject();
        var older = payouts().getFirst();
        first.scriptSubmit(new ProviderOutcome.Accepted("demo-later"));
        second.scriptSubmit(DECLINED);
        after(Duration.ofMinutes(15));
        var newer = payouts().getLast();
        callback(first, older, PAID);
        resolve(older, true);

        callback(first, newer, DECLINED);
        after(Duration.ofMinutes(5));
        after(Duration.ofDays(1));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(2, platform.transfers().all().size(), "nothing more was sent");
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
        assertEquals(0, losses(older));
    }

    @Test
    void aLateWorkerDoesNotSendASchemeReturnAgain() {
        var credit = receive(Market.EG);
        pause.after = "StartReturn";
        pause.meanwhile = () -> {
            clock.advance(Duration.ofMinutes(5));
            platform.staffCredits().resolveReturn(new ResolveReturnCommand(
                    credit.id(), stored(credit).version(), "demo-officer", false, "the scheme has nothing"));
            after(Duration.ofMinutes(15));
        };

        platform.staffCredits().giveBack(new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "DEMO"));

        assertEquals(1, scheme.sent);
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
    }

    @Test
    void aPaymentThatFailedAfterItWasPaidGoesBackToTheCustomerOnceStaffAgree() {
        first.scriptSubmit(PAID);
        var transfer = pay();
        callback(first, transfer, REVERSED);

        assertEquals(TransferState.COMPLETED, platform.transfers().get(transfer.id()).state(), "one message moves no money");
        assertEquals(Map.of(Reason.FAILED_AFTER_PAID, 1L), platform.scheduler().overdueTransfers());

        resolve(transfer, false);

        assertEquals(TransferState.FUNDS_RELEASED, platform.transfers().get(transfer.id()).state());
        assertTrue(platform.ledger().applied(LedgerKeys.refund(transfer.id())));
        assertEquals(Map.of(), platform.scheduler().overdueTransfers());
    }

    /** The one that failed had paid, and the one that paid had not. One payment left, and one was charged. */
    @Test
    void twoProvidersThatWereBothWrongCostNobodyAnything() {
        first.scriptSubmit(DECLINED);
        second.scriptSubmit(PAID);
        var transfer = pay();
        callback(first, transfer, PAID);
        callback(second, transfer, REVERSED);
        var stored = platform.transfers().get(transfer.id());

        resolve(stored, 1, false);
        assertFalse(platform.ledger().applied(LedgerKeys.refund(transfer.id())), "the recipient may have been paid by the other one");
        resolve(stored, 0, true);
        resolve(stored, 1, false);

        assertEquals(TransferState.COMPLETED, platform.transfers().get(transfer.id()).state());
        assertFalse(platform.ledger().applied(LedgerKeys.refund(transfer.id())));
        assertEquals(0, losses(transfer), "the loss that was no loss is taken back");
    }

    @Test
    void aPaymentThatWasPaidAfterAllStaysAsItIs() {
        first.scriptSubmit(PAID);
        var transfer = pay();
        callback(first, transfer, REVERSED);

        resolve(transfer, true);

        assertEquals(TransferState.COMPLETED, platform.transfers().get(transfer.id()).state());
        assertFalse(platform.ledger().applied(LedgerKeys.refund(transfer.id())));
        assertEquals(0, losses(transfer));
    }

    @Test
    void aReturnThatCameBackIsOpenAgain() {
        first.scriptSubmit(PAID);
        var credit = reject();
        var payout = payouts().getFirst();
        callback(first, payout, REVERSED);
        resolve(payout, false);

        assertEquals(IncomingCreditState.RETURN_PENDING, stored(credit).state());
        clock.advance(Duration.ofMinutes(5));
        assertEquals(Map.of(CreditAttention.Reason.RETURN_FAILED, 1L), platform.scheduler().overdueCredits());

        first.scriptSubmit(PAID);
        platform.staffCredits().retryReturn(new StaffDecisionCommand(credit.id(), stored(credit).version(), "demo-officer", "DEMO"));
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(2, first.submitCount());
    }

    /** Two payouts were paid and the one that counted came back. The payer still has the other. */
    @Test
    void aReturnThatCameBackIsNotSentAgainWhenAnOlderPayoutWasPaid() {
        bothDecline();
        var credit = reject();
        var older = payouts().getFirst();
        first.scriptSubmit(PAID);
        after(Duration.ofMinutes(15));
        var newer = payouts().getLast();
        callback(first, older, PAID);
        resolve(older, true);
        assertEquals(1, losses(older));
        callback(first, newer, REVERSED);
        resolve(newer, false);

        assertEquals(1, platform.outbox().all().stream().filter(message -> message.intent() instanceof OutboxIntent.Refund
                && message.stream().equals("money:" + credit.id())).count(), "the refund goes ahead of what spends it");
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
        assertEquals(0, losses(older), "it was the return after all");
        after(Duration.ofDays(1));
        assertEquals(2, first.submitCount());
    }

    /** The payer's account is closed, and the bank gave the money back over the counter. */
    @Test
    void aReturnThatCannotBeSentCanBeRecordedAsPaidAnotherWay() {
        bothDecline();
        var credit = reject();

        var result = platform.staffCredits().resolveReturn(new ResolveReturnCommand(
                credit.id(), stored(credit).version(), "demo-officer", true, "paid at the counter"));

        assertInstanceOf(DecisionResult.Applied.class, result);
        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        platform.workers().relayOutbox();
        assertTrue(Fixtures.sentFromTheReturnAccount(platform.ledger(), credit));
    }

    @Test
    void staffCanGiveBackACreditThatWasAlreadyPaidOut() {
        var credit = receive(Market.EG);
        assertEquals(IncomingCreditState.CREDITED, credit.state());

        platform.staffCredits().giveBack(new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "DEMO"));

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
    }

    /** Oldest first. */
    private List<Transfer> payouts() {
        return platform.transfers().all().stream().sorted(Comparator.comparing(Transfer::createdAt)).toList();
    }

    private IncomingCredit returnThatFailedTwice() {
        bothDecline();
        bothDecline();
        var credit = reject();
        after(Duration.ofMinutes(15));
        assertEquals(2, first.submitCount());
        return credit;
    }

    private void bothDecline() {
        first.scriptSubmit(DECLINED);
        second.scriptSubmit(DECLINED);
    }

    private IncomingCredit reject() {
        var credit = receive(Market.NG);
        platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT");
        return stored(credit);
    }

    private void callback(SyncNipProvider provider, Transfer transfer, ProviderOutcome outcome) {
        platform.callbacks().onOutboundCallback(provider.providerCode(), transfer.providerReference(), outcome);
    }

    /** What staff found out about the first attempt. */
    private void resolve(Transfer transfer, boolean paid) {
        resolve(transfer, 0, paid);
    }

    private void resolve(Transfer transfer, int attempt, boolean paid) {
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), transfer.attempts().get(attempt).id(), "demo-officer", paid, "demo-statement"));
        platform.workers().relayOutbox();
    }

    private void after(Duration time) {
        clock.advance(time);
        platform.scheduler().resumeStuckCredits();
        platform.scheduler().resumeStuckTransfers();
        platform.workers().relayOutbox();
    }

    private IncomingCredit stored(IncomingCredit credit) {
        return platform.credits().get(credit.id());
    }

    private Transfer pay() {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey("demo-key"),
                TransferProfile.CUSTOMER, "demo-source", Market.NG));
    }

    private IncomingCredit receive(Market market) {
        var nigeria = market == Market.NG;
        return platform.callbacks().onInbound(new RawInboundMessage(
                nigeria ? NgPosInboundAdapter.CODE : EgyptianInboundAdapter.CODE, market,
                nigeria ? NgPosInboundAdapter.METHOD : EgyptianInboundAdapter.INSTANT,
                "demo-ref-" + platform.credits().all().size(), new Money(75_000, market.currency()),
                nigeria ? new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887")
                        : new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example"),
                nigeria ? "terminal" : "personal", Fixtures.stamp(market), clock.instant()));
    }

    private static ResolvedAccount account(AcceptanceRequirement acceptance) {
        return new ResolvedAccount("demo", "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }

    private static final class Scheme implements ReturnStrategy {
        private int sent;

        @Override
        public Market market() {
            return Market.EG;
        }

        @Override
        public ReturnResult execute(ReturnInstruction instruction) {
            sent++;
            return new ReturnResult("DEMO_SCHEME", null, "DEMO-RETURN", new ProviderOutcome.Succeeded("demo-scheme"));
        }
    }
}
