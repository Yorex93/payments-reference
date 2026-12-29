package com.fintech.payments.ports;

import java.util.UUID;

/**
 * Idempotency keys for every ledger posting. The prefix says which movement it is, and
 * the id is the aggregate that owns the money, so a redelivered outbox row hits the same
 * key and the ledger returns the original receipt.
 *
 * <ul>
 *   <li>{@code hold:{transferId}} reserves outbound funds before the provider is called.</li>
 *   <li>{@code post:{transferId}} captures that hold after {@code SUCCEEDED}.</li>
 *   <li>{@code release:{transferId}} gives the hold back after a definite failure with no route.
 *       It is never used for {@code UNKNOWN}.</li>
 *   <li>{@code credit:{incomingCreditId}} posts straight to a spendable balance when no
 *       merchant decision is required.</li>
 *   <li>{@code escrow:{incomingCreditId}} parks POS and other acceptance-required funds
 *       in suspense instead of crediting the merchant.</li>
 *   <li>{@code settle:{incomingCreditId}} moves that suspense to the merchant after accept.</li>
 *   <li>{@code return:{incomingCreditId}} funds a return of the credit. The ledger refuses
 *       settle once return has been posted, and the reverse.</li>
 * </ul>
 */
public final class LedgerKeys {
    private LedgerKeys() {
    }

    public static String hold(UUID transferId) {
        return "hold:" + transferId;
    }

    public static String post(UUID transferId) {
        return "post:" + transferId;
    }

    public static String release(UUID transferId) {
        return "release:" + transferId;
    }

    public static String credit(UUID incomingCreditId) {
        return "credit:" + incomingCreditId;
    }

    public static String escrow(UUID incomingCreditId) {
        return "escrow:" + incomingCreditId;
    }

    public static String settle(UUID incomingCreditId) {
        return "settle:" + incomingCreditId;
    }

    /** Gives back money that was captured for a payment which did not arrive. */
    public static String refund(UUID transferId) {
        return "refund:" + transferId;
    }

    /**
     * The four corrections below can each be due more than once for one payment, because a provider can
     * keep changing its answer. The version is the one their decision was saved with, so a redelivery
     * has the same key and the next decision has another.
     *
     * @param paidBy the attempt or the payout that made the extra payment
     */
    public static String writeOff(UUID paidBy, long version) {
        return "write-off:" + paidBy + ":" + version;
    }

    public static String reverseWriteOff(UUID paidBy, long version) {
        return "write-off-reversed:" + paidBy + ":" + version;
    }

    /** Money of a return leaving the return account without a hold of its own. */
    public static String sendReturn(UUID incomingCreditId, long version) {
        return "return-sent:" + incomingCreditId + ":" + version;
    }

    public static String reverseSendReturn(UUID incomingCreditId, long version) {
        return "return-sent-reversed:" + incomingCreditId + ":" + version;
    }

    public static String fundReturn(UUID incomingCreditId) {
        return "return:" + incomingCreditId;
    }
}
