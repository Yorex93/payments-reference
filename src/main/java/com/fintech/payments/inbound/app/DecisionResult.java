package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.domain.IncomingCredit;

/**
 * Result of a merchant or scheduler decision.
 *
 * <p>{@link Applied} means this caller won the optimistic lock and the transition was
 * written. {@link Unchanged} means the credit was already decided, the version was stale,
 * or the deadline had not been reached. Callers must not treat {@code Unchanged} as a
 * failure to retry blindly: the stored credit is the winner's version.
 */
public sealed interface DecisionResult {
    IncomingCredit credit();

    record Applied(IncomingCredit credit) implements DecisionResult {
    }

    record Unchanged(IncomingCredit credit, String reason) implements DecisionResult {
    }
}
