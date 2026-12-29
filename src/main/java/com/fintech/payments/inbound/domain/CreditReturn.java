package com.fintech.payments.inbound.domain;

import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The return of one incoming credit, owned by that aggregate so it cannot outlive the
 * decision that started it.
 *
 * <p>{@code mechanism} is whatever the market strategy reports ({@code OUTBOUND_TRANSFER}
 * for Nigeria, {@code SCHEME_RETURN} for Egypt and South Africa). {@code returnTransferId}
 * is set only when the strategy actually opened an outbound transfer; scheme returns leave
 * it empty and carry {@code schemeMessageType} instead. {@link CreditReturnState#UNKNOWN}
 * means we do not know whether the return moved, so the service must not try a second one.
 *
 * @param attempts how often the money was sent or is about to be, starting at 1
 * @param payouts every transfer that tried to pay it; empty for a scheme return
 * @param retryAt when a failed return is tried again, or null when staff have to look at it
 */
public record CreditReturn(
        UUID id,
        UUID incomingCreditId,
        Money amount,
        String reason,
        String mechanism,
        CreditReturnState state,
        UUID returnTransferId,
        String schemeMessageType,
        String providerRef,
        int attempts,
        Instant retryAt,
        ReturnPayouts payouts
) {
    public CreditReturn {
        if (id == null || incomingCreditId == null || amount == null || state == null || payouts == null) {
            throw new IllegalArgumentException("credit return is incomplete");
        }
        Limits.require(reason, "credit return reason", Limits.REASON);
        if (attempts < 1 || (retryAt != null && state != CreditReturnState.FAILED)) {
            throw new IllegalArgumentException("only a failed return is retried, and it has been tried once");
        }
        if (!fits(state, returnTransferId, payouts)) {
            throw new IllegalStateException("a return that is " + state + " does not fit its payouts");
        }
    }

    /** Once a payout is known to have paid, the return is complete, unless a newer one may still pay as well. */
    private static boolean fits(CreditReturnState state, UUID current, ReturnPayouts payouts) {
        var open = payouts.in(ReturnPayouts.State.OPEN);
        return switch (state) {
            case FUNDING, FAILED, CANCELLED -> open.isEmpty() && payouts.in(ReturnPayouts.State.PAID).isEmpty();
            case REQUESTED -> open.isEmpty();
            case SUBMITTED, UNKNOWN -> open.equals(current == null ? List.of() : List.of(current));
            case COMPLETED -> open.isEmpty() && (current == null || payouts.paid(current));
        };
    }

    static CreditReturn begin(UUID creditId, Money amount, String reason) {
        return new CreditReturn(UUID.randomUUID(), creditId, amount, reason, null, CreditReturnState.FUNDING,
                null, null, null, 1, null, ReturnPayouts.NONE);
    }

    /** What the last attempt left behind is cleared, so a late answer to it cannot count. */
    CreditReturn again() {
        return new CreditReturn(id, incomingCreditId, amount, reason, null, CreditReturnState.FUNDING,
                null, null, null, attempts + 1, null, payouts);
    }

    CreditReturn sending() {
        return new CreditReturn(id, incomingCreditId, amount, reason, null, CreditReturnState.REQUESTED,
                null, null, null, attempts, null, payouts);
    }

    CreditReturn answered(CreditReturnState next, String by, UUID transferId, String message, String reference, Instant retry) {
        var payout = switch (next) {
            case SUBMITTED, UNKNOWN -> ReturnPayouts.State.OPEN;
            case COMPLETED -> ReturnPayouts.State.PAID;
            case FUNDING, REQUESTED, FAILED, CANCELLED -> ReturnPayouts.State.FAILED;
        };
        return new CreditReturn(id, incomingCreditId, amount, reason, by, next, transferId, message, reference, attempts, retry,
                payouts.resting(transferId, payout));
    }

    /** Asked for once more after it had been cancelled. */
    CreditReturn begunAgain(String newReason) {
        return new CreditReturn(id, incomingCreditId, amount, newReason, null, CreditReturnState.FUNDING,
                null, null, null, attempts + 1, null, payouts);
    }

    CreditReturn withPayout(UUID transferId, ReturnPayouts.State payout) {
        return new CreditReturn(id, incomingCreditId, amount, reason, mechanism, state, returnTransferId, schemeMessageType,
                providerRef, attempts, retryAt, payouts.with(transferId, payout));
    }

    /** Whether it may still leave, or have left without an answer. */
    public boolean mayBeOnItsWay() {
        return switch (state) {
            case REQUESTED, SUBMITTED, UNKNOWN -> true;
            case FUNDING, FAILED, COMPLETED, CANCELLED -> false;
        };
    }
}
