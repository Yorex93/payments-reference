package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.domain.Attempt;

import java.time.Instant;
import java.util.UUID;

/**
 * A transfer that needs a person, mostly because its provider does not settle it.
 *
 * @param attemptId    what to resolve, or null for a transfer that is {@code STUCK}
 * @param providerCode null like {@code attemptId}
 * @param since when it was sent, or for a dispute, when the second answer came
 */
public record TransferAttention(UUID transferId, UUID attemptId, String providerCode, Reason reason, Instant since) {
    public enum Reason {
        /** The provider cannot say what happened. The customer's money is held. */
        NO_ANSWER,
        /** The provider says that it failed, and that the money has left. The beneficiary may have it. The hold stays. */
        MONEY_LEFT,
        /** The provider accepted it long ago and never confirmed it. The customer's money is held. */
        NOT_CONFIRMED,
        /** The provider reported a failure and later said it paid. The beneficiary may have been paid at our cost, or twice. */
        PAID_AFTER_FAILURE,
        /** The payment was completed, and then its provider said that it failed. The recipient may have nothing. */
        FAILED_AFTER_PAID,
        /** Something this service needs is away: screening, the directory, or the ledger. Recovery goes on by itself once it is back. */
        STUCK;

        /** Why this attempt needs a person, if it does. */
        public static Reason of(Attempt attempt) {
            return switch (attempt.state()) {
                case DISPUTED -> attempt.failedAfterPaid() ? FAILED_AFTER_PAID : PAID_AFTER_FAILURE;
                case ACCEPTED -> NOT_CONFIRMED;
                case SENDING, UNKNOWN, SUCCEEDED, FAILED -> attempt.failedWithMoneyGone() ? MONEY_LEFT : NO_ANSWER;
            };
        }
    }
}
