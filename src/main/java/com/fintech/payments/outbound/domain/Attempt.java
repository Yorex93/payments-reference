package com.fintech.payments.outbound.domain;

import com.fintech.payments.shared.ProviderOutcome;

import java.time.Instant;
import java.util.UUID;

/**
 * One submission of a {@link Transfer} to one provider. An entity of the transfer, not its
 * own aggregate: the transfer decides whether a new attempt may exist.
 *
 * <p>The attempt is born in {@link AttemptState#SENDING}. While it is open
 * ({@code SENDING}, {@code ACCEPTED}, {@code UNKNOWN}) the transfer will not open another.
 * {@code providerRef} is the scheme's reference, distinct from the transfer's own
 * {@code providerReference}. {@code sequence} starts at 1 and records failover order.
 */
public record Attempt(
        UUID id,
        int sequence,
        String providerCode,
        AttemptState state,
        String providerRef,
        ProviderOutcome outcome,
        Instant createdAt,
        Instant updatedAt
) {
    public Attempt {
        if (id == null || state == null || createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("attempt identity and timestamps are required");
        }
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("providerCode is required");
        }
        if (sequence < 1) {
            throw new IllegalArgumentException("attempt sequence starts at 1");
        }
    }

    public boolean open() {
        return state.open();
    }

    /** Its provider first said paid and then that it failed. Otherwise a dispute is the reverse. */
    public boolean failedAfterPaid() {
        return state == AttemptState.DISPUTED && !outcome.mayHavePaid();
    }

    /** Its provider said that it failed after the money had left, so nobody knows where the money is. */
    public boolean failedWithMoneyGone() {
        return state == AttemptState.UNKNOWN && outcome instanceof ProviderOutcome.Failed;
    }

    /** What the books assume: a payment that is only doubted still counts, and one that is only claimed does not yet. */
    public boolean countsAsPaid() {
        return state == AttemptState.SUCCEEDED || failedAfterPaid();
    }

    public Attempt withOutcome(AttemptState next, ProviderOutcome nextOutcome, String nextProviderRef, Instant now) {
        if (!state.mayBecome(next)) {
            throw new IllegalStateException("an attempt that is " + state + " cannot become " + next);
        }
        // An answer without a reference does not make the earlier one wrong, and the next question needs it.
        var ref = nextProviderRef != null ? nextProviderRef : providerRef;
        return new Attempt(id, sequence, providerCode, next, ref, nextOutcome, createdAt, now);
    }
}
