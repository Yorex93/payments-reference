package com.fintech.payments.outbound.domain;

/**
 * Legal states of an outbound {@link Transfer}.
 *
 * <p>{@code SUBMITTED} means an attempt is in {@code SENDING}. {@code PENDING} means the
 * provider accepted and a callback is still owed. {@code UNKNOWN} means we must not
 * failover and must not release the hold. {@code FUNDS_RELEASED} is reachable only from
 * {@code FAILED}, after a definite "money did not move" outcome and no remaining route, or from
 * {@code COMPLETED}, when staff confirm that a payment reported as paid was not.
 */
public enum TransferState {
    RECEIVED,
    VALIDATED,
    FUNDS_RESERVED,
    SUBMITTED,
    PENDING,
    COMPLETED,
    FAILED,
    FUNDS_RELEASED,
    UNKNOWN,
    REJECTED
}
