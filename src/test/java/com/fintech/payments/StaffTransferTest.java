package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.ResolveAttemptCommand;
import com.fintech.payments.outbound.app.TransferAttention.Reason;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.app.TransferDecision;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A provider that never says what happened, or says two things, must not hold money without anyone knowing. */
class StaffTransferTest {
    private static final ProviderOutcome TIMEOUT = new ProviderOutcome.Unknown("TIMEOUT");
    private static final ProviderOutcome DECLINED = new ProviderOutcome.Failed(false, "DECLINED");
    private static final ProviderOutcome ACCEPTED = new ProviderOutcome.Accepted("demo-ack");
    private static final ProviderOutcome PAID = new ProviderOutcome.Succeeded("demo-paid");

    private final TestClock clock = new TestClock();
    private final SyncNipProvider first = new SyncNipProvider("demo-ng-first");
    private final SyncNipProvider second = new SyncNipProvider("demo-ng-second");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(first)
            .provider(second)
            .policy(Fixtures.priority(Market.NG, true,
                    Fixtures.candidate(first.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                    Fixtures.candidate(second.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 10)))
            .build();

    @Test
    void anUnknownOutcomeIsReportedAfterADayHoweverOftenItIsAskedAbout() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        wait(Duration.ofHours(23));
        assertEquals(Map.of(), platform.scheduler().overdueTransfers());

        wait(Duration.ofHours(1));

        assertTrue(first.statusCount() > 10);
        assertEquals(Map.of(Reason.NO_ANSWER, 1L), platform.scheduler().overdueTransfers());
        assertEquals(List.of(new TransferAttention(transfer.id(), attempt(transfer, 0).id(), first.providerCode(), Reason.NO_ANSWER,
                transfer.createdAt())), platform.staffTransfers().attention(10));
    }

    @Test
    void anAcceptedPaymentMayTakeDays() {
        first.scriptSubmit(ACCEPTED);
        send();
        clock.advance(Duration.ofDays(5).minusSeconds(1));
        assertEquals(Map.of(), platform.scheduler().overdueTransfers());

        clock.advance(Duration.ofSeconds(1));

        assertEquals(Map.of(Reason.NOT_CONFIRMED, 1L), platform.scheduler().overdueTransfers());
    }

    @Test
    void staffWhoFindOutItWasPaidCompleteItOnce() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        clock.advance(Duration.ofDays(1));

        var completed = applied(resolve(transfer, 0, true));

        assertEquals(TransferState.COMPLETED, completed.state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
        assertEquals("demo-evidence", attempt(completed, 0).providerRef());
        assertEquals(new Principal.Staff("demo-officer"), platform.events().recorded().getLast().command().principal());
        assertEquals(Map.of(), platform.scheduler().overdueTransfers());
        assertInstanceOf(TransferDecision.Unchanged.class, resolve(transfer, 0, false));
    }

    @Test
    void theProvidersOwnReferenceIsKept() {
        first.scriptSubmit(ACCEPTED);
        var transfer = send();
        clock.advance(Duration.ofDays(5));

        assertEquals("demo-ack", attempt(applied(resolve(transfer, 0, true)), 0).providerRef());
    }

    @Test
    void staffWhoFindOutItWasNotPaidLetItContinue() {
        first.scriptSubmit(TIMEOUT);
        second.scriptSubmit(DECLINED);
        var transfer = send();
        clock.advance(Duration.ofHours(23));

        var released = applied(resolve(transfer, 0, false));

        assertEquals(TransferState.FUNDS_RELEASED, released.state());
        assertEquals(1, second.submitCount());
    }

    @Test
    void anAttemptThatMayStillBeOnItsWayCannotBeResolved() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        clock.advance(Duration.ofMinutes(1));

        assertInstanceOf(TransferDecision.Unchanged.class, resolve(transfer, 0, false));
        assertEquals(0, second.submitCount());
    }

    @Test
    void aDisputeIsReportedAtOnceAndClosedWithoutTouchingTheCustomersMoney() {
        for (var paid : List.of(true, false)) {
            first.scriptSubmit(DECLINED);
            second.scriptSubmit(DECLINED);
            var transfer = send();
            callback(first, transfer, PAID);
            assertEquals(Map.of(Reason.PAID_AFTER_FAILURE, 1L), platform.scheduler().overdueTransfers());
            var postings = platform.ledger().receipts().size();

            var closed = applied(resolve(transfer, 0, paid));

            assertEquals(TransferState.FUNDS_RELEASED, closed.state());
            assertEquals(paid ? AttemptState.SUCCEEDED : AttemptState.FAILED, attempt(closed, 0).state());
            assertEquals("transfer.dispute_resolved", platform.events().all().getLast().type());
            platform.workers().relayOutbox();
            assertEquals(paid ? -closed.amount().amountMinor() : 0, platform.ledger().balance(LedgerAccounts.lossOn(closed.id())), "our loss, until it is recovered");
            assertEquals(paid ? postings + 1 : postings, platform.ledger().receipts().size());
            assertEquals(Map.of(), platform.scheduler().overdueTransfers());
        }
    }

    @Test
    void whileAnotherProviderHasThePaymentADisputeKeepsTheHold() {
        var transfer = disputedWhileSecondIsPending();
        assertInstanceOf(TransferDecision.Unchanged.class, resolve(transfer, 0, true), "the second provider may still pay");

        callback(second, transfer, DECLINED);
        wait(Duration.ofHours(3));

        assertEquals(TransferState.UNKNOWN, stored(transfer).state());
        assertFalse(platform.ledger().applied(LedgerKeys.release(transfer.id())));
        assertEquals(TransferState.COMPLETED, applied(resolve(transfer, 0, true)).state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    @Test
    void aDisputeThatWasAMistakeFreesTheHold() {
        var transfer = disputedWhileSecondIsPending();
        callback(second, transfer, DECLINED);

        assertEquals(TransferState.FUNDS_RELEASED, applied(resolve(transfer, 0, false)).state());
    }

    @Test
    void aResolutionNeedsAPersonAndEvidenceThatFits() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        var attempt = attempt(transfer, 0).id();

        assertThrows(IllegalArgumentException.class, () -> new ResolveAttemptCommand(transfer.id(), attempt, Reason.NO_ANSWER, " ", true, "demo-evidence"));
        assertThrows(IllegalArgumentException.class, () -> new ResolveAttemptCommand(transfer.id(), attempt, Reason.NO_ANSWER, "demo-officer", true, "x".repeat(129)));
    }

    private Transfer disputedWhileSecondIsPending() {
        first.scriptSubmit(DECLINED);
        second.scriptSubmit(ACCEPTED);
        var transfer = send();
        callback(first, transfer, PAID);
        assertEquals(TransferState.PENDING, stored(transfer).state());
        return transfer;
    }

    /** Lets the scheduler run every few minutes, as it would. */
    private void wait(Duration time) {
        for (var passed = Duration.ZERO; passed.compareTo(time) < 0; passed = passed.plusMinutes(10)) {
            clock.advance(Duration.ofMinutes(10));
            platform.scheduler().runStatusChecks(clock.instant());
            platform.scheduler().resumeStuckTransfers();
        }
    }

    private void callback(SyncNipProvider provider, Transfer transfer, ProviderOutcome outcome) {
        platform.callbacks().onOutboundCallback(provider.providerCode(), transfer.providerReference(), outcome);
    }

    /** Staff asked the provider while it still said nothing. Since then it has failed, been given back, and claimed to be paid. */
    @Test
    void whatStaffFoundOutEarlierDoesNotCloseADisputeTheyHaveNotSeen() {
        first.scriptSubmit(TIMEOUT);
        second.scriptSubmit(DECLINED);
        var transfer = send();
        wait(Duration.ofDays(1));
        assertEquals(Reason.NO_ANSWER, platform.staffTransfers().attention(10).getFirst().reason());
        platform.callbacks().onOutboundCallback(first.providerCode(), transfer.providerReference(), DECLINED);
        platform.scheduler().resumeStuckTransfers();
        platform.callbacks().onOutboundCallback(first.providerCode(), transfer.providerReference(), PAID);
        assertEquals(Reason.PAID_AFTER_FAILURE, platform.staffTransfers().attention(10).getFirst().reason());

        var decision = platform.staffTransfers().resolve(new ResolveAttemptCommand(
                transfer.id(), attempt(transfer, 0).id(), Reason.NO_ANSWER, "demo-officer", false, "demo-list-of-this-morning"));

        assertInstanceOf(TransferDecision.Unchanged.class, decision);
        assertEquals(1, platform.staffTransfers().attention(10).size(), "somebody still has to look at it");
    }

    /** The statement did not show it because the provider had only just taken it. It may still pay. */
    @Test
    void whatStaffFoundOutEarlierDoesNotOverrideAProviderThatHasAcceptedSince() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        wait(Duration.ofDays(1));
        assertEquals(Reason.NO_ANSWER, platform.staffTransfers().attention(10).getFirst().reason());
        callback(first, transfer, ACCEPTED);

        var decision = platform.staffTransfers().resolve(new ResolveAttemptCommand(
                transfer.id(), attempt(transfer, 0).id(), Reason.NO_ANSWER, "demo-officer", false, "demo-list-of-this-morning"));

        assertInstanceOf(TransferDecision.Unchanged.class, decision);
        assertEquals(TransferState.PENDING, stored(transfer).state(), "the money stays held");
    }

    /** Failed, but the money has left: the beneficiary may have it. An older "we cannot find it" does not settle that. */
    @Test
    void whatStaffFoundOutEarlierDoesNotOverrideAProviderThatSaysTheMoneyLeft() {
        first.scriptSubmit(TIMEOUT);
        var transfer = send();
        wait(Duration.ofDays(1));
        var read = platform.staffTransfers().attention(10).getFirst().reason();
        callback(first, transfer, new ProviderOutcome.Failed(true, "DEBITED_NOT_CREDITED"));
        callback(first, transfer, TIMEOUT); // not knowing takes nothing back

        var decision = platform.staffTransfers().resolve(new ResolveAttemptCommand(
                transfer.id(), attempt(transfer, 0).id(), read, "demo-officer", false, "demo-list-of-this-morning"));

        assertInstanceOf(TransferDecision.Unchanged.class, decision);
        assertEquals(TransferState.UNKNOWN, stored(transfer).state(), "the money stays held");
        assertNotEquals(read, platform.staffTransfers().attention(10).getFirst().reason(), "staff see what the provider says");
    }

    private TransferDecision resolve(Transfer transfer, int attempt, boolean paid) {
        return platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), attempt(transfer, attempt).id(), "demo-officer", paid, "demo-evidence"));
    }

    private static Transfer applied(TransferDecision decision) {
        return assertInstanceOf(TransferDecision.Applied.class, decision, decision::toString).transfer();
    }

    private Transfer stored(Transfer transfer) {
        return platform.transfers().get(transfer.id());
    }

    private static Attempt attempt(Transfer transfer, int index) {
        return transfer.attempts().get(index);
    }

    private Transfer send() {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(250_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey(intent.id().toString()), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
    }
}
