package com.fintech.payments.ports;

import com.fintech.payments.shared.Money;

/**
 * Proof that a ledger key was applied. A second call with the same key returns the same
 * receipt instead of posting again. {@code accountRef} is the suspense account, the
 * merchant account, or the source account, depending on the movement.
 *
 * @param source      the ledger's own name for where the money came from, as {@link CoreBankingPort#nameOf} gives it
 * @param destination the same for where it went
 */
public record PostingReceipt(
        String idempotencyKey,
        String operation,
        Money amount,
        String reference,
        String accountRef,
        String source,
        String destination
) {
}
