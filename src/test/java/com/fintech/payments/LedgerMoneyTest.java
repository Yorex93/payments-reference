package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.InternalCreditNotice;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins what happens when the ledger says no, and that a book transfer reaches its recipient. */
class LedgerMoneyTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());
    private static final String SOURCE = "demo-source-ng";
    private static final String RECIPIENT = "0001112223";

    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip").scriptSubmit(new ProviderOutcome.Succeeded("demo-ref"));
    private final PaymentsComposition platform = PaymentsComposition.builder().account(Market.NG, "0001112223", Fixtures.account("0001112223")).account(Market.NG, "0001112224", Fixtures.account("0001112224"))
            .clock(clock)
            .interceptor(crash)
            .provider(nip)
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @Test
    void aRefusedHoldRejectsTheTransferWithoutSending() {
        platform.ledger().refuseDebits(SOURCE, "INSUFFICIENT_FUNDS");

        var transfer = confirm("demo-poor", TransferProfile.CUSTOMER);

        assertEquals(TransferState.REJECTED, transfer.state());
        assertEquals("INSUFFICIENT_FUNDS", transfer.failureReason());
        assertEquals(0, nip.submitCount());
    }

    @Test
    void aHoldRefusedDuringRecoveryIsNotRetriedForever() {
        crash.after("CreateTransfer");
        assertThrows(CrashAfter.Crash.class, () -> confirm("demo-poor-later", TransferProfile.CUSTOMER));
        platform.ledger().refuseDebits(SOURCE, "INSUFFICIENT_FUNDS");

        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckTransfers();

        assertEquals(TransferState.REJECTED, platform.transfers().all().getFirst().state());
    }

    @Test
    void aBookTransferMovesTheHoldToTheRecipient() {
        var transfer = confirm("demo-book", TransferProfile.INTERNAL);

        var capture = platform.ledger().find(LedgerKeys.post(transfer.id())).orElseThrow();
        assertEquals(RECIPIENT, capture.accountRef());
    }

    @Test
    void aCrashAfterCompletingABookTransferStillCreditsTheRecipient() {
        crash.after("CompleteInternalTransfer");
        assertThrows(CrashAfter.Crash.class, () -> confirm("demo-book-crash", TransferProfile.INTERNAL));
        var transfer = platform.transfers().all().getFirst();
        assertEquals(TransferState.COMPLETED, transfer.state());
        assertTrue(platform.internalCredits().all().isEmpty());

        platform.workers().relayOutbox();

        assertEquals(transfer.id(), platform.internalCredits().all().getFirst().sourceTransferId());
        assertTrue(platform.customerPayments().find(new CustomerPaymentKey(transfer.id(), CustomerPaymentLeg.CREDIT)).isPresent());
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    @Test
    void aRedeliveredBookTransferIsRecordedOnce() {
        var notice = new InternalCreditNotice(UUID.randomUUID(), RECIPIENT, AMOUNT, Market.NG, clock.instant());
        var caller = new Caller(new Principal.SystemJob("relay"), "demo-trace", null);
        platform.inbound().record(notice, caller);
        platform.inbound().record(notice, caller);

        assertEquals(1, platform.internalCredits().all().size());
    }

    @Test
    void onlyAReturnMaySpendFromAReturnAccount() {
        var stolen = LedgerAccounts.returnOf(UUID.randomUUID());

        assertThrows(IllegalArgumentException.class, () -> new ConfirmCommand(UUID.randomUUID(), "demo-caller",
                new IdempotencyKey("demo-steal"), TransferProfile.CUSTOMER, stolen, Market.NG));
        assertFalse(LedgerAccounts.isReturn(SOURCE));
    }

    /** The account of a loss may go below zero, so a payment from it would be money from nowhere. */
    @Test
    void nobodyMaySpendFromTheAccountOfALoss() {
        var loss = LedgerAccounts.lossOn(UUID.randomUUID());

        for (var profile : TransferProfile.values()) {
            assertThrows(IllegalArgumentException.class, () -> new ConfirmCommand(UUID.randomUUID(), "demo-caller",
                    new IdempotencyKey("demo-loss"), profile, loss, Market.NG), profile.name());
        }
    }

    private Transfer confirm(String key, TransferProfile profile) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, RECIPIENT), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), profile, SOURCE, Market.NG));
    }
}
