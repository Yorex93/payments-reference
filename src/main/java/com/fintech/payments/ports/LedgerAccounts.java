package com.fintech.payments.ports;

import java.util.UUID;

/** Account references that payments create, next to the ones customers bring. */
public final class LedgerAccounts {
    private static final String RETURN_PREFIX = "return:";
    private static final String LOSS_PREFIX = "loss:";

    private LedgerAccounts() {
    }

    /** Holds the money of one return between taking it back and sending it out. */
    public static String returnOf(UUID creditId) {
        return RETURN_PREFIX + creditId;
    }

    /** What providers paid out for one transfer beyond what anybody was charged for. Its balance is minus that amount. */
    public static String lossOn(UUID transferId) {
        return LOSS_PREFIX + transferId;
    }

    public static boolean isLoss(String accountRef) {
        return accountRef != null && accountRef.startsWith(LOSS_PREFIX);
    }

    public static UUID creditOf(String returnAccount) {
        return UUID.fromString(returnAccount.substring(RETURN_PREFIX.length()));
    }

    public static boolean isReturn(String accountRef) {
        return accountRef != null && accountRef.startsWith(RETURN_PREFIX);
    }
}
