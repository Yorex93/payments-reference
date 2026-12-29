package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;

final class Decisions {
    private Decisions() {
    }

    /** Null when the credit is still what the person deciding saw. */
    static DecisionResult.Unchanged stale(IncomingCredit credit, long expectedVersion, IncomingCreditState required) {
        if (credit.state() != required) {
            return new DecisionResult.Unchanged(credit, "state is " + credit.state());
        }
        if (credit.version() != expectedVersion) {
            return new DecisionResult.Unchanged(credit, "version is " + credit.version() + ", not " + expectedVersion);
        }
        return null;
    }
}
