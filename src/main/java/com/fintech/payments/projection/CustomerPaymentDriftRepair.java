package com.fintech.payments.projection;

import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.TransactionRunner;

/**
 * Compares source snapshots against {@code customer_payments} and repairs missing or
 * version-lagging rows through the same {@link CustomerPaymentProjector} the outbox uses.
 *
 * <p>The job does not invent a second write path. A row whose stored version is already
 * greater than or equal to the source is left alone, which is the same guard a late
 * redelivery hits.
 */
public final class CustomerPaymentDriftRepair {
    private final CustomerPaymentStore store;
    private final CustomerPaymentProjector projector;
    private final TransactionRunner transactions;

    public CustomerPaymentDriftRepair(
            CustomerPaymentStore store,
            CustomerPaymentProjector projector,
            TransactionRunner transactions
    ) {
        this.store = store;
        this.projector = projector;
        this.transactions = transactions;
    }

    /** Almost every row is already right, so only the others pay for a transaction. */
    public Result repair(CustomerPaymentSnapshot source) {
        var stored = store.find(new CustomerPaymentKey(source.paymentId(), CustomerPaymentLeg.valueOf(source.leg())));
        if (stored.isPresent() && stored.get().sourceVersion() >= source.sourceVersion()) {
            return Result.CURRENT;
        }
        transactions.inTransaction(() -> projector.project(source));
        return stored.isEmpty() ? Result.WAS_MISSING : Result.WAS_BEHIND;
    }

    public enum Result { CURRENT, WAS_MISSING, WAS_BEHIND }
}
