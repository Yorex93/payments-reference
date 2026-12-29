package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.QueryCustomerPaymentsCommand;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import com.google.cloud.spanner.DatabaseClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole service on a real database and a real ledger, as several instances that share
 * nothing in memory. A crash is a fresh instance on the same database.
 */
@Testcontainers(disabledWithoutDocker = true)
class SpannerFormanceFlowTest {
    private static final long BALANCE = 100_000;
    private static final String CUSTOMER = "customer";
    private static final String MERCHANT = "merchant";
    private static FormanceCoreBanking ledger;

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip");
    private DatabaseClient database;

    @BeforeAll
    static void startContainers() {
        FormanceContainer.url();
        SpannerContainer.freshDatabase();
    }

    @BeforeEach
    void freshDatabaseAndLedger() {
        database = SpannerContainer.freshDatabase();
        ledger = new FormanceCoreBanking(FormanceContainer.url(), "e2e-" + UUID.randomUUID(), Duration.ofSeconds(10));
        ledger.createLedger();
        for (var payment = 1; payment <= 6; payment++) {
            nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-ref-" + payment));
        }
        receive(instance(), CUSTOMER, BALANCE);
        instance().workers().relayOutbox();
        assertEquals(BALANCE, balance(CUSTOMER));
    }

    @Test
    void aTransferCanBeConfirmedOnOneInstanceDeliveredByAnotherAndReadOnAThird() {
        var transfer = send(instance(), "key", TransferProfile.CUSTOMER, 40_000, "0001112223");
        assertEquals(TransferState.COMPLETED, transfer.state());

        instance().workers().relayOutbox();

        assertEquals(60_000, balance(CUSTOMER));
        var feed = instance().queryCustomerPayments().query(new QueryCustomerPaymentsCommand(CUSTOMER, null, 10));
        assertEquals(2, feed.items().size());
        assertEquals(CustomerPaymentStatus.COMPLETED, feed.items().getFirst().status());
        assertEquals(transfer, send(instance(), "key", TransferProfile.CUSTOMER, 40_000, "0001112223"));
        assertEquals(1, nip.submitCount());
    }

    /** The two adapters name accounts and postings their own way, so the comparison has to hold on the real ones. */
    @Test
    void theLedgerAgreesWithEveryKindOfFinishedPayment() {
        send(instance(), "paid", TransferProfile.CUSTOMER, 10_000, "0001112223");
        send(instance(), "book", TransferProfile.INTERNAL, 10_000, "friend");
        var returned = receive(instance(), "terminal", 5_000);
        instance().api().reject(returned.id(), returned.version(), "wrong amount");
        var accepted = receive(instance(), "terminal", 6_000);
        instance().api().accept(accepted.id(), accepted.version(), "demo-merchant");
        nip = new SyncNipProvider("demo-ng-nip");
        nip.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        assertEquals(TransferState.FAILED, send(instance(), "declined", TransferProfile.CUSTOMER, 10_000, "0001112223").state());
        instance().workers().relayOutbox();
        clock.advance(Duration.ofMinutes(20));
        instance().scheduler().resumeStuckTransfers();

        assertEquals(0, instance().scheduler().compareWithLedger(), () -> instance().ledgerDifferences().open(10).toString());
    }

    @Test
    void aCrashBeforeTheHoldIsFinishedByAnotherInstance() {
        crash.after("CreateTransfer");
        assertThrows(CrashAfter.Crash.class, () -> send(instance(), "crash", TransferProfile.CUSTOMER, 40_000, "0001112223"));

        clock.advance(Duration.ofMinutes(5));
        instance().scheduler().resumeStuckTransfers();
        instance().workers().relayOutbox();

        assertEquals(TransferState.COMPLETED, instance().transfers().all().getFirst().state());
        assertEquals(1, nip.submitCount());
        assertEquals(60_000, balance(CUSTOMER));
    }

    @Test
    void aBookTransferSurvivesACrashAndPaysTheRecipientOnce() {
        crash.after("CompleteInternalTransfer");
        assertThrows(CrashAfter.Crash.class, () -> send(instance(), "book", TransferProfile.INTERNAL, 40_000, "friend"));

        instance().workers().relayOutbox();
        instance().workers().relayOutbox();

        assertEquals(60_000, balance(CUSTOMER));
        assertEquals(40_000, balance("friend-main"));
        assertEquals(1, instance().internalCredits().all().size());
    }

    @Test
    void aRejectedPosPaymentGoesBackToThePayer() {
        var waiting = receive(instance(), "terminal", 5_000);
        instance().api().reject(waiting.id(), waiting.version(), "wrong amount");
        instance().workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, instance().credits().get(waiting.id()).state());
        assertEquals(0, balance(MERCHANT));
        assertEquals(0, balance(LedgerAccounts.returnOf(waiting.id())));
    }

    @Test
    void aBlockedCreditWaitsInSuspenseAndIsPaidOnceWhenStaffReleaseIt() {
        var stopping = instance();
        stopping.screening().setInbound(ScreeningAdvice.BLOCK);
        var held = receive(stopping, CUSTOMER, 5_000);
        instance().workers().relayOutbox();
        assertEquals(BALANCE, balance(CUSTOMER));

        instance().staffCredits().release(new StaffDecisionCommand(held.id(), held.version(), "demo-officer", "false alarm"));
        instance().workers().relayOutbox();
        instance().workers().relayOutbox();

        assertEquals(IncomingCreditState.CREDITED, instance().credits().get(held.id()).state());
        assertEquals(BALANCE + 5_000, balance(CUSTOMER));
        assertTrue(ledger.find(LedgerKeys.credit(held.id())).isEmpty());
        assertEquals(0, instance().workers().backlog().messages());
    }

    @Test
    void aBlockedCreditCanGoBackBeforeTheRelayHasEscrowedIt() {
        var stopping = instance();
        stopping.screening().setInbound(ScreeningAdvice.BLOCK);
        var held = receive(stopping, CUSTOMER, 5_000);

        instance().staffCredits().giveBack(new StaffDecisionCommand(held.id(), held.version(), "demo-officer", "not allowed"));
        instance().workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, instance().credits().get(held.id()).state());
        assertEquals(BALANCE, balance(CUSTOMER));
        assertEquals(0, balance(LedgerAccounts.returnOf(held.id())));
        assertEquals(0, instance().workers().backlog().messages());
    }

    @Test
    void aFailedReturnIsRetriedFromTheMoneySetAside() {
        nip = new SyncNipProvider("demo-ng-nip")
                .scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"))
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-second"));
        var waiting = receive(instance(), "terminal", 5_000);
        instance().api().reject(waiting.id(), waiting.version(), "wrong amount");
        for (var minutes = 0; minutes < 30; minutes += 3) {
            instance().workers().relayOutbox();
            clock.advance(Duration.ofMinutes(3));
            instance().scheduler().resumeStuckTransfers();
            instance().scheduler().resumeStuckCredits();
        }
        instance().workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, instance().credits().get(waiting.id()).state());
        assertEquals(2, nip.submitCount());
        assertEquals(0, balance(LedgerAccounts.returnOf(waiting.id())));
        assertEquals(0, balance(MERCHANT));
    }

    @Test
    void aLongRefusalStillGivesTheMoneyBack() {
        nip = new SyncNipProvider("demo-ng-nip").scriptSubmit(new ProviderOutcome.Failed(false, "x".repeat(300)));

        send(instance(), "wordy", TransferProfile.CUSTOMER, 40_000, "0001112223");
        instance().workers().relayOutbox();
        clock.advance(Duration.ofMinutes(5));
        instance().scheduler().resumeStuckTransfers();

        assertEquals(TransferState.FUNDS_RELEASED, instance().transfers().all().getFirst().state());
        assertEquals(BALANCE, balance(CUSTOMER));
    }

    @Test
    void moneyForAnUnknownAccountGoesBackThroughTheRealLedger() {
        var unmatched = receive(instance(), "nobody", 5_000);
        instance().workers().relayOutbox();

        instance().staffCredits().giveBack(new StaffDecisionCommand(unmatched.id(), unmatched.version(), "demo-officer", "no such account"));
        instance().workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, instance().credits().get(unmatched.id()).state());
        assertEquals(0, balance(LedgerAccounts.returnOf(unmatched.id())));
        assertEquals(0, instance().workers().backlog().messages());
    }

    @Test
    void racingPaymentsFromSeveralInstancesNeverOverspend() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = IntStream.range(0, 6).<Callable<Transfer>>mapToObj(index ->
                    () -> send(instance(), "race-" + index, TransferProfile.CUSTOMER, 30_000, "0001112223")).toList();
            var states = new ArrayList<TransferState>();
            for (var future : executor.invokeAll(tasks)) {
                states.add(future.get().state());
            }
            assertEquals(3, states.stream().filter(TransferState.COMPLETED::equals).count(), states.toString());
            assertEquals(3, states.stream().filter(TransferState.REJECTED::equals).count(), states.toString());
        }
        instance().workers().relayOutbox();

        assertEquals(3, nip.submitCount());
        assertEquals(10_000, balance(CUSTOMER));
        assertEquals(0, instance().workers().backlog().messages());
    }

    private PaymentsComposition instance() {
        return PaymentsComposition.builder()
                .clock(clock)
                .stores(PaymentStores.spanner(database, clock))
                .ledger(ledger)
                .deliverInBackground()
                .interceptor(crash)
                .provider(nip)
                .inboundProvider(new NgPosInboundAdapter())
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .account(Market.NG, "friend", Fixtures.account("friend-main"))
                .account(Market.NG, CUSTOMER, new ResolvedAccount(CUSTOMER, CUSTOMER,
                        new DestinationPolicy("VIRTUAL_ACCOUNT", "demo-owner", AcceptanceRequirement.NONE, CUSTOMER)))
                .account(Market.NG, "terminal", new ResolvedAccount("terminal", MERCHANT,
                        new DestinationPolicy("POS_TERMINAL", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, MERCHANT)))
                .build();
    }

    private static Transfer send(PaymentsComposition instance, String key, TransferProfile profile, long amount, String recipient) {
        var intent = instance.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(amount, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, recipient), "API", Fixtures.stamp(Market.NG)));
        return instance.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), profile, CUSTOMER, Market.NG));
    }

    private static IncomingCredit receive(PaymentsComposition instance, String account, long amount) {
        return instance.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "ref-" + UUID.randomUUID(),
                new Money(amount, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887"),
                account, Fixtures.stamp(Market.NG), Instant.now()));
    }

    private static long balance(String account) {
        return ledger.balance(account, Market.NG.currency());
    }
}
