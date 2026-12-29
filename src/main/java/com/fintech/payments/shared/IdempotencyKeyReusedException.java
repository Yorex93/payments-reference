package com.fintech.payments.shared;

/** The key already belongs to a different payment. Nothing was done. */
public final class IdempotencyKeyReusedException extends RuntimeException {
    public IdempotencyKeyReusedException() {
        super("the idempotency key was used for a different payment");
    }
}
