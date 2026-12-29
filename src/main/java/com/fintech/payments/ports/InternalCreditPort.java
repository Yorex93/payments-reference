package com.fintech.payments.ports;
import com.fintech.payments.shared.Caller;

/**
 * How outbound tells inbound that a book transfer completed. A port, not a dependency
 * from {@code outbound} to {@code inbound}, so the two aggregates stay in different
 * packages. The composition root sets the delegate after both services are constructed.
 */
public interface InternalCreditPort {
    void record(InternalCreditNotice notice, Caller caller);

    /** A payout of a return was paid after it had failed, or the reverse. May be told more than once. */
    void payoutChanged(OutboxIntent.ReturnPayoutChanged change, Caller caller);
}
