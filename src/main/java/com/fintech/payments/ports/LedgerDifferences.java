package com.fintech.payments.ports;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Payments that do not agree with the ledger, kept until they do or until staff explain them. */
public interface LedgerDifferences {
    enum Kind { TRANSFER, CREDIT }

    record Difference(UUID paymentId, Kind kind, String what, Instant since) {
    }

    /** Says what is wrong now if this payment is open already. Does nothing if it was explained. */
    void found(UUID paymentId, Kind kind, String what);

    /**
     * For a payment that staff explained: opens it again if something else is wrong now.
     *
     * @return false if it was not explained, or if this is what was explained
     */
    boolean reopen(UUID paymentId, String what);

    /** The payment agrees with the ledger again. An explanation does not cover what happens to it later. */
    void gone(UUID paymentId);

    /** Oldest first. */
    List<Difference> open(int limit);

    long count();

    /**
     * @param read what staff read about it. An explanation covers that and nothing else
     * @return false if there is no open difference for this payment
     * @throws ChangedSinceReadException if something else is wrong by now
     */
    boolean settle(UUID paymentId, String read, String actor, String note);

    final class ChangedSinceReadException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public ChangedSinceReadException(UUID paymentId) {
            super("something else is wrong with " + paymentId + " by now; read it again");
        }
    }
}
