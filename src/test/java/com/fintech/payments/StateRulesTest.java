package com.fintech.payments;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fintech.payments.inbound.domain.CreditReturn;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Every transition from every state. The flows ask first and never call a wrong one, so without
 * this nobody would notice if the models themselves stopped refusing.
 */
class StateRulesTest {
    private static final UUID PAYOUT = UUID.randomUUID();
    private static final Instant NOW = Fixtures.CLOCK.instant();
    private static final Money AMOUNT = new Money(5_000, Currency.NGN);
    private static final Destination DEMO = new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223");
    private static final ProviderOutcome DECLINED = new ProviderOutcome.Failed(false, "DECLINED");
    private static final ProviderOutcome PAID = new ProviderOutcome.Succeeded("demo-paid");
    private static final String ESCROW = "demo-escrow";
    private static final Set<IncomingCreditState> IN_ESCROW =
            EnumSet.of(IncomingCreditState.IN_REVIEW, IncomingCreditState.BLOCKED, IncomingCreditState.AWAITING_ACCEPTANCE);

    @Test
    void aTransferMovesOnlyFromTheStatesThatAllowIt() {
        var sendable = EnumSet.of(TransferState.FUNDS_RESERVED, TransferState.SUBMITTED, TransferState.PENDING, TransferState.UNKNOWN);
        assertAll(
                () -> transfer("validate", EnumSet.of(TransferState.RECEIVED), t -> t.validate(NOW)),
                () -> transfer("reserveFunds", EnumSet.of(TransferState.VALIDATED), t -> t.reserveFunds(NOW)),
                () -> transfer("reject", EnumSet.of(TransferState.RECEIVED, TransferState.VALIDATED), t -> t.reject("NO", NOW)),
                () -> transfer("beginAttempt", sendable, t -> t.beginAttempt(Fixtures.decision("demo-second"), NOW)),
                () -> transfer("fail", sendable, t -> t.fail("NO_ROUTE", NOW)),
                () -> transfer("releaseFunds", EnumSet.of(TransferState.FAILED), t -> t.releaseFunds(NOW)),
                () -> transfer("noteStatusCheck", EnumSet.of(TransferState.PENDING, TransferState.UNKNOWN), t -> t.noteStatusCheck(NOW)),
                () -> transfer("dispute a failure", EnumSet.allOf(TransferState.class), t -> t.dispute(t.latestAttempt().id(), PAID, "late", NOW)),
                () -> only("dispute a payment", TransferState.class, EnumSet.of(TransferState.COMPLETED, TransferState.FAILED, TransferState.FUNDS_RELEASED, TransferState.REJECTED),
                        state -> transfer(state, attempt(AttemptState.SUCCEEDED, PAID)),
                        t -> t.dispute(t.latestAttempt().id(), DECLINED, null, NOW)),
                () -> only("resolveDispute", TransferState.class,
                        EnumSet.of(TransferState.COMPLETED, TransferState.FAILED, TransferState.FUNDS_RELEASED, TransferState.REJECTED),
                        state -> transfer(state, attempt(AttemptState.DISPUTED, PAID)),
                        t -> t.resolveDispute(t.latestAttempt().id(), true, "statement", NOW)));
    }

    @Test
    void onlyABookTransferCompletesWithoutAProvider() {
        only("completeInternal", TransferState.class, EnumSet.of(TransferState.FUNDS_RESERVED),
                state -> transfer(state, TransferProfile.INTERNAL, List.of()), t -> t.completeInternal(NOW));
        assertRefused(() -> transfer(TransferState.FUNDS_RESERVED, TransferProfile.CUSTOMER, List.of()).completeInternal(NOW));
        assertRefused(() -> transfer(TransferState.FUNDS_RESERVED, TransferProfile.INTERNAL,
                List.of(attempt(AttemptState.FAILED, DECLINED))).completeInternal(NOW));
    }

    @ParameterizedTest
    @EnumSource(value = AttemptState.class, names = {"SENDING", "ACCEPTED", "UNKNOWN"})
    void aTransferIsNotFinishedWhileAProviderMayStillPay(AttemptState open) {
        var attempt = attempt(open, open == AttemptState.SENDING ? null : new ProviderOutcome.Unknown("SILENT"));

        assertRefused(() -> transfer(TransferState.SUBMITTED, attempt).fail("NO_ROUTE", NOW));
        assertRefused(() -> transfer(TransferState.SUBMITTED, attempt).beginAttempt(Fixtures.decision("demo-second"), NOW));
        for (var finished : List.of(TransferState.COMPLETED, TransferState.FAILED, TransferState.FUNDS_RELEASED, TransferState.REJECTED)) {
            assertRefused(() -> transfer(finished, attempt));
        }
    }

    @Test
    void anAttemptWithoutADisputeHasNothingToResolve() {
        var paid = transfer(TransferState.COMPLETED, attempt(AttemptState.SUCCEEDED, PAID));

        assertRefused(() -> paid.resolveDispute(paid.latestAttempt().id(), false, "statement", NOW));
    }

    @Test
    void theNextQuestionComesLaterAndLaterButNeverAfterHalfAnHour() {
        assertEquals(Duration.ofSeconds(5), waitAfter(Duration.ZERO));
        assertEquals(Duration.ofSeconds(5), waitAfter(Duration.ofSeconds(10)));
        assertEquals(Duration.ofSeconds(6), waitAfter(Duration.ofSeconds(12)));
        assertEquals(Duration.ofMinutes(30), waitAfter(Duration.ofHours(1)));
        assertEquals(Duration.ofMinutes(30), waitAfter(Duration.ofDays(2)));
    }

    private static Duration waitAfter(Duration age) {
        var asked = transfer(TransferState.PENDING, attempt(AttemptState.ACCEPTED, new ProviderOutcome.Accepted("demo-ref")))
                .noteStatusCheck(NOW.plus(age)).state();
        return Duration.between(NOW.plus(age), asked.nextStatusCheckAt());
    }

    @Test
    void aCreditMovesOnlyFromTheStatesThatAllowIt() {
        var account = Fixtures.account("demo-beneficiary");
        var returning = EnumSet.of(IncomingCreditState.RETURN_PENDING);
        var returned = EnumSet.of(IncomingCreditState.RETURNED);
        assertAll(
                () -> credit("enterScreening", EnumSet.of(IncomingCreditState.RECEIVED), c -> c.enterScreening(account, NOW)),
                () -> credit("credit", EnumSet.of(IncomingCreditState.SCREENING), c -> c.credit(NOW)),
                () -> credit("inReview", EnumSet.of(IncomingCreditState.SCREENING), c -> c.inReview(ESCROW, NOW)),
                () -> credit("block", EnumSet.of(IncomingCreditState.SCREENING), c -> c.block(ESCROW, NOW)),
                () -> credit("clearHold", EnumSet.of(IncomingCreditState.IN_REVIEW, IncomingCreditState.BLOCKED), c -> c.clearHold("demo-officer", "OK", NOW)),
                () -> credit("accept", EnumSet.of(IncomingCreditState.AWAITING_ACCEPTANCE), c -> c.accept("demo-merchant", NOW)),
                () -> credit("beginReturn", EnumSet.of(IncomingCreditState.AWAITING_ACCEPTANCE, IncomingCreditState.CREDITED,
                        IncomingCreditState.IN_REVIEW, IncomingCreditState.BLOCKED), c -> c.beginReturn("NO", NOW)),
                () -> credit("completeReturn", returning, c -> c.completeReturn("DEMO", null, null, "ref", NOW)),
                () -> credit("markReturnUnknown", returning, c -> c.markReturnUnknown("DEMO", null, null, "ref", NOW)),
                () -> credit("reopenReturn", returned, c -> c.reopenReturn(NOW)),
                () -> credit("returnedBy", returned, c -> c.notePaid(PAYOUT, NOW).state().returnedBy(PAYOUT, NOW)),
                () -> credit("notePaid", EnumSet.of(IncomingCreditState.RETURN_PENDING, IncomingCreditState.RETURNED),
                        c -> c.notePaid(PAYOUT, NOW)));
        assertRefused(() -> credit(IncomingCreditState.RETURNED).returnedBy(PAYOUT, NOW));
        assertRefused(() -> credit(IncomingCreditState.RETURNED).noteUnpaid(PAYOUT, NOW));
        assertRefused(() -> credit(IncomingCreditState.CREDITED).noteUnpaid(PAYOUT, NOW));
    }

    @Test
    void moneyWaitsForAMerchantOnlyWhereOneHasToAccept() {
        only("awaitAcceptance", IncomingCreditState.class, EnumSet.of(IncomingCreditState.SCREENING),
                state -> credit(state, AcceptanceRequirement.MERCHANT_ACCEPTANCE, returnIn(state)), c -> c.awaitAcceptance(NOW, ESCROW, NOW));
        assertRefused(() -> credit(IncomingCreditState.SCREENING).awaitAcceptance(NOW, ESCROW, NOW));
        assertRefused(() -> credit(IncomingCreditState.SCREENING, AcceptanceRequirement.MERCHANT_ACCEPTANCE, null).credit(NOW));
    }

    @Test
    void onlyAFailedReturnIsRetriedAndOnlyAFundedOneIsSent() {
        only("retryReturn", CreditReturnState.class, EnumSet.of(CreditReturnState.FAILED), StateRulesTest::returning, c -> c.retryReturn(NOW));
        only("sendReturn", CreditReturnState.class, EnumSet.of(CreditReturnState.FUNDING), StateRulesTest::returning, c -> c.sendReturn(NOW));
    }

    @Test
    void aCreditIsReturnedExactlyWhenItsReturnIsComplete() {
        var policy = AcceptanceRequirement.NONE;
        assertRefused(() -> credit(IncomingCreditState.RETURNED, policy, null));
        assertRefused(() -> credit(IncomingCreditState.RETURN_PENDING, policy, null));
        assertRefused(() -> credit(IncomingCreditState.RETURNED, policy, creditReturn(CreditReturnState.FAILED)));
        assertRefused(() -> credit(IncomingCreditState.RETURN_PENDING, policy, creditReturn(CreditReturnState.COMPLETED)));
        assertRefused(() -> credit(IncomingCreditState.CREDITED, policy, creditReturn(CreditReturnState.FAILED)));
        assertRefused(() -> credit(IncomingCreditState.RETURN_PENDING, policy, creditReturn(CreditReturnState.CANCELLED)));
    }

    /** Every combination of a return and one payout, against the rule written out. */
    @Test
    void aReturnFitsItsPayouts() {
        for (var state : CreditReturnState.values()) {
            for (var payout : ReturnPayouts.State.values()) {
                for (var current : new UUID[]{null, PAYOUT}) {
                    var allowed = switch (payout) {
                        case OPEN -> current != null && (state == CreditReturnState.SUBMITTED || state == CreditReturnState.UNKNOWN);
                        case FAILED -> current == null || !(state == CreditReturnState.SUBMITTED || state == CreditReturnState.UNKNOWN
                                || state == CreditReturnState.COMPLETED);
                        case PAID -> state == CreditReturnState.COMPLETED || state == CreditReturnState.REQUESTED
                                || (current == null && (state == CreditReturnState.SUBMITTED || state == CreditReturnState.UNKNOWN));
                    };
                    Runnable build = () -> new CreditReturn(UUID.randomUUID(), UUID.randomUUID(), AMOUNT, "NO", null, state, current,
                            null, null, 1, null, new ReturnPayouts(List.of(new ReturnPayouts.Payout(PAYOUT, payout))));
                    if (allowed) {
                        build.run();
                    } else {
                        assertRefused(build);
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = IncomingCreditState.class, names = {"IN_REVIEW", "BLOCKED", "AWAITING_ACCEPTANCE"})
    void moneyThatWaitsIsInEscrow(IncomingCreditState waiting) {
        assertRefused(() -> credit(waiting, null, AcceptanceRequirement.NONE, null));
    }

    /** Sent to two providers, which both declined. */
    static Change<Transfer> declinedTwice() {
        return Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey("demo-key"), Market.NG, "API", TransferProfile.CUSTOMER,
                        AMOUNT, DEMO, "demo-source", Fixtures.stamp(Market.NG), NOW)
                .then(t -> t.validate(NOW)).then(t -> t.reserveFunds(NOW))
                .then(t -> t.beginAttempt(Fixtures.decision("demo-first"), NOW)).then(t -> t.recordOutcome(t.latestAttempt().id(), DECLINED, NOW))
                .then(t -> t.beginAttempt(Fixtures.decision("demo-second"), NOW)).then(t -> t.recordOutcome(t.latestAttempt().id(), DECLINED, NOW));
    }

    private static void transfer(String name, Set<TransferState> allowed, Consumer<Transfer> transition) {
        only(name, TransferState.class, allowed, state -> transfer(state, attempt(AttemptState.FAILED, DECLINED)), transition);
    }

    private static void credit(String name, Set<IncomingCreditState> allowed, Consumer<IncomingCredit> transition) {
        only(name, IncomingCreditState.class, allowed, StateRulesTest::credit, transition);
    }

    private static <S extends Enum<S>, T> void only(String name, Class<S> states, Set<S> allowed, Function<S, T> in, Consumer<T> transition) {
        var worked = EnumSet.noneOf(states);
        for (var state : states.getEnumConstants()) {
            var before = in.apply(state);
            try {
                transition.accept(before);
                worked.add(state);
            } catch (IllegalStateException refused) {
                // what most states have to do
            }
        }
        assertEquals(allowed, worked, name);
    }

    private static void assertRefused(Runnable action) {
        assertThrows(IllegalStateException.class, action::run);
    }

    private static Attempt attempt(AttemptState state, ProviderOutcome outcome) {
        return new Attempt(UUID.randomUUID(), 1, "demo-first", state, null, outcome, NOW, NOW);
    }

    private static Transfer transfer(TransferState state, Attempt attempt) {
        return transfer(state, TransferProfile.CUSTOMER, List.of(attempt));
    }

    private static Transfer transfer(TransferState state, TransferProfile profile, List<Attempt> attempts) {
        return new Transfer(UUID.randomUUID(), 3, state, "demo-caller", new IdempotencyKey("demo-key"), null, Market.NG, "API", profile,
                AMOUNT, DEMO, "demo-source", "demo-reference", Fixtures.stamp(Market.NG), attempts, NOW, NOW, null, null);
    }

    private static IncomingCredit credit(IncomingCreditState state) {
        return credit(state, AcceptanceRequirement.NONE, returnIn(state));
    }

    private static IncomingCredit returning(CreditReturnState state) {
        return credit(switch (state) {
                    case COMPLETED -> IncomingCreditState.RETURNED;
                    case CANCELLED -> IncomingCreditState.CREDITED;
                    case FUNDING, REQUESTED, SUBMITTED, FAILED, UNKNOWN -> IncomingCreditState.RETURN_PENDING;
                },
                AcceptanceRequirement.NONE, creditReturn(state));
    }

    private static CreditReturn returnIn(IncomingCreditState state) {
        return switch (state) {
            case RETURN_PENDING -> creditReturn(CreditReturnState.REQUESTED);
            case RETURNED -> creditReturn(CreditReturnState.COMPLETED);
            case RECEIVED, SCREENING, IN_REVIEW, BLOCKED, AWAITING_ACCEPTANCE, CREDITED -> null;
        };
    }

    private static CreditReturn creditReturn(CreditReturnState state) {
        return new CreditReturn(UUID.randomUUID(), UUID.randomUUID(), AMOUNT, "NO", null, state, null, null, null, 1, null, ReturnPayouts.NONE);
    }

    private static IncomingCredit credit(IncomingCreditState state, AcceptanceRequirement acceptance, CreditReturn creditReturn) {
        return credit(state, IN_ESCROW.contains(state) ? ESCROW : null, acceptance, creditReturn);
    }

    private static IncomingCredit credit(IncomingCreditState state, String escrow, AcceptanceRequirement acceptance, CreditReturn creditReturn) {
        return new IncomingCredit(UUID.randomUUID(), 3, state, Market.NG, "DEMO", "demo-provider", "demo-ref", AMOUNT, DEMO, "demo-account",
                "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-beneficiary"), escrow, creditReturn,
                null, null, NOW, NOW, Fixtures.stamp(Market.NG));
    }
}
