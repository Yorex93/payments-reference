package com.fintech.payments.ports;

/**
 * The ledger said no and moved nothing, for example because the account is short of funds.
 * Throw it only for a definite refusal: a timeout or an outage is any other exception, so
 * the caller tries again instead of turning the customer away.
 */
public final class FundsRefusedException extends RuntimeException {
    private final String reason;

    public FundsRefusedException(String reason) {
        super("the ledger refused: " + reason);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
