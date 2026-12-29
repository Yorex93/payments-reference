package com.fintech.payments.outbound.domain;

/**
 * Lifecycle of one provider submission.
 *
 * <p>{@link #SENDING} is the send-once fence: it is written before the provider is called,
 * so a crash mid-call still counts as "we may have sent". {@link #UNKNOWN} stays open for
 * the same reason — failover would be a second send. {@link #ACCEPTED} stays open until a
 * callback or status query closes it. Only {@link #SUCCEEDED} and {@link #FAILED} release
 * the fence, and {@link #FAILED} is used only when the provider says money did not move.
 * {@link #DISPUTED} is an attempt whose provider changed its answer after the money had been
 * dealt with: it failed and then was paid, or the reverse. Staff find out which answer is true.
 */
public enum AttemptState {
    SENDING,
    ACCEPTED,
    SUCCEEDED,
    FAILED,
    UNKNOWN,
    DISPUTED;

    /** No answer is quite final: the provider may change it. After the money was dealt with, that is a dispute. */
    boolean mayBecome(AttemptState next) {
        return switch (this) {
            case SENDING, ACCEPTED, UNKNOWN -> next != SENDING && next != DISPUTED;
            case FAILED -> next == SUCCEEDED || next == UNKNOWN || next == DISPUTED;
            case DISPUTED -> next == SUCCEEDED || next == FAILED;
            case SUCCEEDED -> next == DISPUTED;
        };
    }

    /**
     * @return whether this attempt still forbids another send on the same transfer
     */
    public boolean open() {
        return switch (this) {
            case SENDING, ACCEPTED, UNKNOWN -> true;
            case SUCCEEDED, FAILED, DISPUTED -> false;
        };
    }
}
