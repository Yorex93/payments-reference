package com.fintech.payments.shared;

/**
 * Caller-supplied idempotency token for confirm. Uniqueness is {@code callerId} plus
 * this value, so the key is not global. Ledger idempotency is a different convention
 * ({@code hold:}, {@code post:}, {@code release:}) and lives in {@code LedgerKeys}.
 */
public record IdempotencyKey(String value) {
    public IdempotencyKey {
        value = Limits.require(value, "idempotency key", Limits.IDENTIFIER).strip();
    }
}
