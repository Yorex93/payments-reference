package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryLedgerDifferences;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.LedgerCheck;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The payments say one thing and the ledger another. */
class LedgerCheckTest {
    private static final Money AMOUNT = new Money(5_000, Currency.NGN);

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final InMemoryCoreBanking ledger = new InMemoryCoreBanking();
    private final Set<String> hidden = new HashSet<>();
    private final Set<String> unreadable = new HashSet<>();
    private final List<String> looked = new ArrayList<>();
    private boolean tampered;
    private String fromElsewhere;
    private String toElsewhere;
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock).interceptor(crash).ledger(seenLedger()).deliverInBackground().provider(nip)
            .inboundProvider(new NgPosInboundAdapter())
            .account(Market.NG, "terminal", new ResolvedAccount("demo", "demo-merchant",
                    new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-settlement")))
            .account(Market.NG, "personal", Fixtures.account("demo-personal"))
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @Test
    void aFinishedPaymentWithoutItsPostingIsCounted() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        assertEquals(TransferState.COMPLETED, pay().state());
        assertEquals(0, mismatches(), "the relay gets a moment");

        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());

        platform.workers().relayOutbox();
        assertEquals(0, mismatches());
    }

    /** The key is there, but somebody corrected the posting by hand, and wrongly. */
    @Test
    void aPostingOfAnotherAmountIsADifference() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        pay();
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(20));
        tampered = true;

        assertEquals(1, mismatches());
    }

    @Test
    void aDifferenceStaysUntilItIsGoneOrStaffExplainIt() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var transfer = pay();
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());

        clock.advance(Duration.ofDays(3));
        assertEquals(1, mismatches(), "nobody has dealt with it");
        assertEquals(transfer.id(), platform.ledgerDifferences().open(10).getFirst().paymentId());

        assertTrue(explain(transfer.id(), "posted by hand"));
        assertFalse(explain(transfer.id(), "posted by hand"));
        assertEquals(0, mismatches());
    }

    /** Staff explained what they saw, and not what goes wrong with the same payment later. */
    @Test
    void anExplainedPaymentThatDiffersInAnotherWayIsListedAgain() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var transfer = pay();
        platform.workers().relayOutbox();
        ledger.writeOff("demo-by-hand", transfer.id(), AMOUNT);
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());
        assertTrue(explain(transfer.id(), "a fee"));

        // The payment changes, so it is compared again: first with the same difference, then with another one.
        assertEquals(0, mismatches());
        platform.callbacks().onOutboundCallback(nip.providerCode(), transfer.providerReference(), new ProviderOutcome.Failed(false, "REVERSED"));
        clock.advance(Duration.ofMinutes(25));
        assertEquals(0, mismatches());
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), transfer.latestAttempt().id(), "demo-officer", false, "demo-statement"));
        clock.advance(Duration.ofMinutes(25));

        assertEquals(1, mismatches());
        var open = platform.ledgerDifferences().open(10).getFirst();
        assertEquals(transfer.id(), open.paymentId());
        assertTrue(open.what().contains("lacks"), open.what());
    }

    /** A change is dated before it is committed, so one can appear behind the place where the last run ended. */
    @Test
    void aChangeThatAppearsALittleLateIsStillCompared() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        pay();
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(16));
        assertEquals(0, mismatches());

        // The last run ended a minute after this payment. Its posting disappears, as if it had only now been committed.
        hidden.add(LedgerKeys.post(platform.transfers().all().getFirst().id()));

        assertEquals(1, mismatches());
    }

    /** Otherwise another scheduler would start the same work, and this one's result would be lost. */
    @Test
    void aComparisonThatTakesLongerThanItsLeaseKeepsIt() {
        var events = new InMemoryEventLog();
        var stores = PaymentStores.inMemory(events, clock);
        var seenByOther = new AtomicInteger();
        var other = scheduler(stores, events, seenByOther::incrementAndGet);
        var seen = new AtomicInteger();
        var slow = scheduler(stores, events, () -> {
            clock.advance(Duration.ofMinutes(12));
            if (seen.incrementAndGet() == 3) {
                other.scheduler().compareWithLedger();
            }
        });
        for (var index = 0; index < 3; index++) {
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
            pay(slow, "demo-slow-" + index);
        }
        clock.advance(Duration.ofMinutes(20));
        var started = clock.instant();

        slow.scheduler().compareWithLedger();

        assertEquals(3, seen.get());
        assertEquals(0, seenByOther.get(), "the first one is still at it");
        assertEquals(started.minus(Duration.ofMinutes(15)), stores.jobPositions().position("compare-with-ledger").orElseThrow());
    }

    /** @param onLook runs whenever this scheduler looks for a posting that ends a payment */
    private PaymentsComposition scheduler(PaymentStores stores, InMemoryEventLog events, Runnable onLook) {
        var watched = (CoreBankingPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CoreBankingPort.class}, (_, method, args) -> {
            if (method.getName().equals("find") && ((String) args[0]).startsWith("post:")) {
                onLook.run();
            }
            try {
                return method.invoke(ledger, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
        return PaymentsComposition.builder().clock(clock).ledger(watched).stores(stores).provider(nip).ledgerCheckAtOnce(1)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
    }

    /** Everything that is wrong is named, so a second thing is not taken for the one that staff explained. */
    @Test
    void anExplanationDoesNotHideALossThatIsNotBooked() {
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        var transfer = pay();
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();
        assertEquals(TransferState.FUNDS_RELEASED, platform.transfers().get(transfer.id()).state());
        hidden.add(LedgerKeys.release(transfer.id()));
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());
        assertTrue(explain(transfer.id(), "released by hand"));

        platform.callbacks().onOutboundCallback(nip.providerCode(), transfer.providerReference(), new ProviderOutcome.Succeeded("demo-late"));
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), transfer.attempts().getFirst().id(), "demo-officer", true, "demo-statement"));
        clock.advance(Duration.ofMinutes(20));

        assertEquals(1, mismatches());
        var what = platform.ledgerDifferences().open(10).getFirst().what();
        assertTrue(what.contains("release") && what.contains("losses"), what);
    }

    /** Staff looked into one thing for days. Meanwhile another went wrong with the same payment. */
    @Test
    void staffExplainOnlyWhatTheyHaveRead() {
        var transfer = declinedWithAFeeOf1();
        assertEquals(1, mismatches());
        var read = platform.ledgerDifferences().open(10).getFirst().what();
        paidAfterAll(transfer);
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());

        assertThrows(LedgerDifferences.ChangedSinceReadException.class,
                () -> platform.ledgerDifferences().settle(transfer.id(), read, "demo-officer", "a fee"));

        assertEquals(1, mismatches(), "nobody has read about the loss");
    }

    /** The ledger is away for the only comparison that would have seen the change. */
    @Test
    void anExplainedPaymentThatCannotBeReadIsComparedLater() {
        var transfer = declinedWithAFeeOf1();
        assertEquals(1, mismatches());
        assertTrue(explain(transfer.id(), "a fee"));
        paidAfterAll(transfer);
        clock.advance(Duration.ofMinutes(30));
        unreadable.add(LedgerKeys.refund(transfer.id()));
        assertEquals(1, mismatches());

        unreadable.clear();
        clock.advance(Duration.ofDays(2));

        assertEquals(1, mismatches());
        assertTrue(platform.ledgerDifferences().open(10).getFirst().what().contains("losses of 5000"));
    }

    private Transfer declinedWithAFeeOf1() {
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        var transfer = pay();
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();
        platform.workers().relayOutbox();
        ledger.writeOff("demo-by-hand", transfer.id(), new Money(1, Currency.NGN));
        clock.advance(Duration.ofMinutes(20));
        return transfer;
    }

    private void paidAfterAll(Transfer transfer) {
        platform.callbacks().onOutboundCallback(nip.providerCode(), transfer.providerReference(), new ProviderOutcome.Succeeded("demo-late"));
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), transfer.attempts().getFirst().id(), "demo-officer", true, "demo-statement"));
    }

    /** The same for a credit: the escrow was explained, and then the merchant's money is missing. */
    @Test
    void anExplainedEscrowDoesNotHideAMissingSettlement() {
        var waiting = receive("terminal", "demo-ref-1");
        platform.workers().relayOutbox();
        hidden.add(LedgerKeys.escrow(waiting.id()));
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());
        assertTrue(explain(waiting.id(), "posted by hand"));

        clock.advance(Duration.ofMinutes(-10));
        assertEquals(IncomingCreditState.CREDITED, accept(waiting).state());
        clock.advance(Duration.ofMinutes(30));

        assertEquals(1, mismatches());
    }

    /** Staff see the start of it, and a change behind the part that was cut still counts as a change. */
    @Test
    void aLongListOfWrongThingsFitsItsColumn() {
        var things = "the ledger lacks something; ".repeat(20);

        assertEquals("short", LedgerCheck.fitting("short"));
        assertEquals(256, LedgerCheck.fitting(things).length());
        assertNotEquals(LedgerCheck.fitting(things + "a"), LedgerCheck.fitting(things + "b"));
    }

    /** The other scheduler repeats this work anyway, and only one of them may say how far the job has come. */
    @Test
    void aComparisonThatLostItsLeaseStops() {
        var events = new InMemoryEventLog();
        var stores = PaymentStores.inMemory(events, clock);
        var seen = new AtomicInteger();
        var late = scheduler(stores, events, () -> {
            if (seen.incrementAndGet() == 1) {
                clock.advance(Duration.ofMinutes(31));
                assertTrue(stores.jobPositions().begin("compare-with-ledger", "demo-other", Duration.ofMinutes(30), Instant.EPOCH).isPresent());
            }
        });
        for (var index = 0; index < 4; index++) {
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
            pay(late, "demo-late-" + index);
        }
        clock.advance(Duration.ofMinutes(20));

        assertThrows(IllegalStateException.class, () -> late.scheduler().compareWithLedger());

        assertTrue(seen.get() < 4, "it went on for " + seen);
        assertTrue(stores.jobPositions().position("compare-with-ledger").isEmpty());
    }

    /** The first run looks back a day. Later ones go on from where the last one ended, however long ago. */
    @Test
    void nothingIsMissedWhileNoSchedulerRuns() {
        assertEquals(0, mismatches());
        clock.advance(Duration.ofHours(1));
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        pay();
        clock.advance(Duration.ofDays(10));

        assertEquals(1, mismatches());
    }

    @Test
    void aSecondPaymentThatWasNotBookedAsALossIsADifference() {
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        var transfer = pay();
        platform.callbacks().onOutboundCallback(nip.providerCode(), transfer.providerReference(), new ProviderOutcome.Succeeded("demo-late"));
        platform.workers().relayOutbox();
        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(), transfer.id(),
                transfer.attempts().getFirst().id(), "demo-officer", true, "demo-statement"));
        clock.advance(Duration.ofMinutes(20));

        assertEquals(1, mismatches());
        platform.workers().relayOutbox();
        assertEquals(0, mismatches());
    }

    /** It is listed and looked at again, and the next comparison starts where this one ended. */
    @Test
    void aPaymentThatCannotBeReadDoesNotHoldUpTheOthers() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var bad = pay();
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var good = pay("demo-good");
        assertEquals(TransferState.COMPLETED, good.state());
        platform.workers().relayOutbox();
        unreadable.add(LedgerKeys.post(bad.id()));
        clock.advance(Duration.ofMinutes(25));

        assertEquals(1, mismatches());
        assertEquals(bad.id(), platform.ledgerDifferences().open(10).getFirst().paymentId());

        looked.clear();
        clock.advance(Duration.ofMinutes(30));
        assertEquals(1, mismatches());
        assertFalse(looked.contains(LedgerKeys.post(good.id())), "it was compared already");

        unreadable.clear();
        assertEquals(0, mismatches());
    }

    @Test
    void whatIsWrongIsSaidAsSoonAsItIsKnown() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var transfer = pay();
        unreadable.add(LedgerKeys.post(transfer.id()));
        clock.advance(Duration.ofMinutes(20));
        assertEquals(1, mismatches());

        unreadable.clear();
        assertEquals(1, mismatches());

        assertTrue(platform.ledgerDifferences().open(10).getFirst().what().contains("lacks"));
    }

    /** That is an outage. The same payments are compared once it is over. */
    @Test
    void aLedgerThatDoesNotAnswerIsNoDifferenceInEveryPayment() {
        for (var index = 0; index <= LedgerCheck.UNREAD_IN_AN_OUTAGE; index++) {
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
            unreadable.add(LedgerKeys.post(pay("demo-many-" + index).id()));
        }
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(20));

        assertThrows(IllegalStateException.class, this::mismatches);
        assertEquals(0, platform.ledgerDifferences().count());

        unreadable.clear();
        looked.clear();
        assertEquals(0, mismatches());
        assertTrue(looked.size() > LedgerCheck.UNREAD_IN_AN_OUTAGE);
    }

    /** Each posting that a credit needs in its state, taken away one at a time. */
    @Test
    void aCreditWithoutOneOfItsPostingsIsCounted() {
        var direct = receive("personal", "demo-ref-1");
        var waiting = receive("terminal", "demo-ref-2");
        var accepted = accept(receive("terminal", "demo-ref-3"));
        assertEquals(IncomingCreditState.CREDITED, accepted.state());
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
        var toReturn = receive("terminal", "demo-ref-4");
        var returned = platform.api().reject(toReturn.id(), toReturn.version(), "DEMO_NO").credit();
        assertEquals(IncomingCreditState.RETURNED, returned.state());
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(20));
        assertEquals(0, mismatches());

        for (var key : List.of(LedgerKeys.credit(direct.id()), LedgerKeys.escrow(waiting.id()), LedgerKeys.escrow(accepted.id()),
                LedgerKeys.settle(accepted.id()), LedgerKeys.fundReturn(returned.id()), LedgerKeys.post(returned.creditReturn().returnTransferId()))) {
            assertTrue(ledger.applied(key), key);
            hidden.add(key);
            assertEquals(1, differencesAmongAll(), key + " is missing");
            hidden.clear();
            assertEquals(0, differencesAmongAll(), key);
        }
        tampered = true;
        assertEquals(5, differencesAmongAll(), "every payment has a posting of another amount");
    }

    /** The key and the amount are right. Booked by hand from the wrong account, it would charge a customer twice. */
    @Test
    void aPostingBetweenOtherAccountsIsADifference() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var paid = pay();
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        var released = pay("demo-declined");
        var book = payAccount("personal");
        var direct = receive("personal", "demo-ref-1");
        var accepted = accept(receive("terminal", "demo-ref-2"));
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
        var toReturn = receive("terminal", "demo-ref-3");
        var returned = platform.api().reject(toReturn.id(), toReturn.version(), "DEMO_NO").credit();
        platform.workers().relayOutbox();
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();
        platform.workers().relayOutbox();
        assertEquals(0, differencesAmongAll());

        for (var key : List.of(LedgerKeys.post(paid.id()), LedgerKeys.release(released.id()), LedgerKeys.post(book.id()), LedgerKeys.credit(direct.id()),
                LedgerKeys.escrow(accepted.id()), LedgerKeys.settle(accepted.id()), LedgerKeys.fundReturn(returned.id()))) {
            assertTrue(ledger.applied(key), key);
            fromElsewhere = key;
            assertEquals(1, differencesAmongAll(), key + " comes from elsewhere");
            fromElsewhere = null;
            toElsewhere = key;
            assertEquals(1, differencesAmongAll(), key + " goes elsewhere");
            toElsewhere = null;
        }
    }

    /** A payer paid twice, and only one of the payments booked. */
    @Test
    void aReturnPaidTwiceNeedsALossAndAnEmptyAccount() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-return"));
        var waiting = receive("terminal", "demo-ref-1");
        var returned = platform.api().reject(waiting.id(), waiting.version(), "DEMO_NO").credit();
        platform.workers().relayOutbox();
        assertEquals(0, differencesAmongAll());

        var payout = returned.creditReturn().returnTransferId();
        ledger.writeOff("demo-by-hand", payout, AMOUNT);
        assertEquals(1, differencesAmongAll(), "a loss nobody made");
        ledger.reverseWriteOff("demo-by-hand-back", payout, AMOUNT);
        ledger.reverseSendReturn("demo-by-hand-return", returned.id(), AMOUNT);
        assertEquals(1, differencesAmongAll(), "money left in the account of a finished return");
    }

    @Test
    void aDifferenceThatIsGoneIsClosedHoweverManyOlderOnesThereAre() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var paid = pay();
        platform.workers().relayOutbox();
        var found = new InMemoryLedgerDifferences(clock);
        for (var older = 0; older < 1_000; older++) {
            found.found(UUID.randomUUID(), LedgerDifferences.Kind.TRANSFER, "demo-permanent");
        }
        clock.advance(Duration.ofMinutes(1));
        found.found(paid.id(), LedgerDifferences.Kind.TRANSFER, "demo-repaired");

        new LedgerCheck(platform.transfers(), platform.credits(), platform.internalCredits(), null, seenLedger(), found, 8).compare(clock.instant(), clock.instant(), () -> { });

        assertEquals(1_000, found.count());
    }

    private long differencesAmongAll() {
        var found = new InMemoryLedgerDifferences(clock);
        new LedgerCheck(platform.transfers(), platform.credits(), platform.internalCredits(), null, seenLedger(), found, 8).compare(Instant.EPOCH, clock.instant(), () -> { });
        return found.count();
    }

    private IncomingCredit accept(IncomingCredit waiting) {
        return platform.api().accept(waiting.id(), waiting.version(), "demo-merchant").credit();
    }

    private IncomingCredit receive(String account, String reference) {
        return platform.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD,
                reference, AMOUNT, new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), account, Fixtures.stamp(Market.NG), clock.instant()));
    }

    /** The real one, except that it can hide a posting or show another amount than was posted. */
    private CoreBankingPort seenLedger() {
        return (CoreBankingPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CoreBankingPort.class}, (_, method, args) -> {
            try {
                if (method.getName().equals("find")) {
                    synchronized (looked) {
                        looked.add((String) args[0]);
                    }
                    if (unreadable.contains((String) args[0])) {
                        throw new IllegalStateException("demo-timeout");
                    }
                }
                if (method.getName().equals("find") && hidden.contains((String) args[0])) {
                    return Optional.empty();
                }
                var answer = method.invoke(ledger, args);
                return answer instanceof Optional<?> found && found.isPresent()
                        ? Optional.of(changed((PostingReceipt) found.get()))
                        : answer;
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
    }

    private PostingReceipt changed(PostingReceipt posted) {
        return new PostingReceipt(posted.idempotencyKey(), posted.operation(), tampered ? new Money(1, Currency.NGN) : posted.amount(),
                posted.reference(), posted.accountRef(),
                posted.idempotencyKey().equals(fromElsewhere) ? "demo-elsewhere" : posted.source(),
                posted.idempotencyKey().equals(toElsewhere) ? "demo-elsewhere" : posted.destination());
    }

    @Test
    void aHoldLeftBehindByADeadWorkerIsGivenBack() {
        crash.after("CreateTransfer");
        assertThrows(CrashAfter.Crash.class, this::pay);
        clock.advance(Duration.ofDays(2));
        platform.scheduler().resumeStuckTransfers();
        var transfer = platform.transfers().all().getFirst();
        assertEquals(TransferState.REJECTED, transfer.state());
        // The worker had asked for the hold and died before it could learn of the rejection.
        ledger.reserveHold(LedgerKeys.hold(transfer.id()), transfer.id(), transfer.amount(), transfer.sourceAccountId());
        clock.advance(Duration.ofMinutes(20));

        assertEquals(1, mismatches());
        platform.workers().relayOutbox();

        assertTrue(ledger.applied(LedgerKeys.release(transfer.id())));
        assertEquals(0, mismatches());
    }

    /** As staff do it: with what the list says now. */
    private boolean explain(UUID payment, String note) {
        var read = platform.ledgerDifferences().open(10).stream()
                .filter(open -> open.paymentId().equals(payment)).map(LedgerDifferences.Difference::what).findFirst();
        return platform.ledgerDifferences().settle(payment, read.orElse("nothing"), "demo-officer", note);
    }

    private long mismatches() {
        return platform.scheduler().compareWithLedger();
    }

    private Transfer pay() {
        return pay("demo-key");
    }

    private Transfer pay(String key) {
        return pay(platform, key);
    }

    private Transfer payAccount(String recipient) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, recipient), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey("demo-book"),
                TransferProfile.INTERNAL, "demo-source", Market.NG));
    }

    private static Transfer pay(PaymentsComposition platform, String key) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, "demo-source", Market.NG));
    }
}
