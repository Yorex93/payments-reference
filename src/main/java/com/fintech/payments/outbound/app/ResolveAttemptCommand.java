package com.fintech.payments.outbound.app;

import com.fintech.payments.shared.Limits;

import java.util.UUID;

/**
 * What staff found out about one attempt.
 *
 * @param read     why the attempt waited when they looked. What they found out answers that and not
 *                 what the provider has said since
 * @param paid     whether the beneficiary has the money from this attempt. {@code false} lets the
 *                 transfer try another provider or give the money back
 * @param evidence where they looked it up. Kept as the attempt's reference if the provider gave none
 */
public record ResolveAttemptCommand(UUID transferId, UUID attemptId, TransferAttention.Reason read, String actor, boolean paid, String evidence) {
    public ResolveAttemptCommand {
        if (transferId == null || attemptId == null) {
            throw new IllegalArgumentException("transferId and attemptId are required");
        }
        if (read == null) {
            throw new IllegalArgumentException("reason is required");
        }
        Limits.require(actor, "actor", Limits.IDENTIFIER);
        evidence = Limits.require(evidence, "evidence", Limits.IDENTIFIER).strip();
    }
}
