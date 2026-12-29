package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.domain.Transfer;

/** Result of a staff decision. {@link Unchanged} means nothing was written, and says why. */
public sealed interface TransferDecision {
    Transfer transfer();

    record Applied(Transfer transfer) implements TransferDecision {
    }

    record Unchanged(Transfer transfer, String reason) implements TransferDecision {
    }
}
