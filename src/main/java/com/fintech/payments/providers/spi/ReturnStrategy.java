package com.fintech.payments.providers.spi;

import java.util.UUID;
import java.util.Optional;
import com.fintech.payments.shared.Market;

/**
 * How one market gives money back. The inbound service selects an implementation by
 * market and does not switch on the market itself. Nigeria and Kenya pay the original payer
 * with a new outbound transfer. Egypt and South Africa emit a scheme return message and do
 * not open a transfer.
 */
public interface ReturnStrategy {
    Market market();

    ReturnResult execute(ReturnInstruction instruction);

    /**
     * What became of a return that was sent earlier. Empty when this market cannot say, in
     * which case somebody has to reconcile it. Moves no money.
     */
    default Optional<ReturnResult> progress(UUID returnTransferId) {
        return Optional.empty();
    }

    /** Whether executing the same return twice sends it once. Recovery repeats only those. */
    default boolean repeatable() {
        return false;
    }
}
