package com.fintech.payments.outbound.app;

import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.TransferProfile;

import java.util.UUID;

/**
 * Turns a prepared intent into a transfer. {@code idempotencyKey} is scoped by
 * {@code callerId}: two callers may reuse the same key string without colliding, and
 * the same caller retrying this command must get the original transfer back.
 * {@code profile} selects customer payout, book transfer, treasury, or a return.
 */
public record ConfirmCommand(
        UUID intentId,
        String callerId,
        IdempotencyKey idempotencyKey,
        TransferProfile profile,
        String sourceAccountId,
        Market market
) {
    public ConfirmCommand {
        Limits.require(callerId, "caller", Limits.IDENTIFIER);
        Limits.require(sourceAccountId, "source account", Limits.IDENTIFIER);
        if (LedgerAccounts.isLoss(sourceAccountId)) {
            throw new IllegalArgumentException("nobody may spend from the account of a loss");
        }
        if (LedgerAccounts.isReturn(sourceAccountId) != (profile == TransferProfile.RETURN)) {
            throw new IllegalArgumentException("only a return may spend from a return account");
        }
    }
}
