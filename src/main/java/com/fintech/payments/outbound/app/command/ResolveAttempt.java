package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.app.TransferDecision;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Records what staff found out about an attempt whose provider gave no final answer, or two
 * that contradict each other. While the money is held, their answer counts like a provider's.
 * Once it is settled, only the dispute is closed.
 */
public final class ResolveAttempt implements Command<ResolveAttempt.Params, TransferDecision> {
    public record Params(UUID transferId, UUID attemptId, TransferAttention.Reason read, boolean paid, String evidence) {
    }

    private final TransferRepository transfers;
    private final Clock clock;
    private final Duration recoverAfter;

    /** @param recoverAfter how long until a request can no longer be on its way to the provider */
    public ResolveAttempt(TransferRepository transfers, Clock clock, Duration recoverAfter) {
        this.transfers = transfers;
        this.clock = clock;
        this.recoverAfter = recoverAfter;
    }

    @Override
    public TransferDecision run(Caller caller, Params params, UnitOfWork uow) {
        var transfer = transfers.get(params.transferId());
        var attempt = transfer.attempt(params.attemptId());
        var obstacle = obstacle(transfer, attempt, params.read(), params.paid());
        if (obstacle != null) {
            return new TransferDecision.Unchanged(transfer, obstacle);
        }
        var now = clock.instant();
        if (transfer.settled()) {
            var closed = uow.save(transfer.resolveDispute(attempt.id(), params.paid(), params.evidence(), now));
            owed(transfer, closed, attempt.id()).forEach(uow::enqueue);
            OutboundProjections.of(closed).forEach(uow::enqueue);
            return new TransferDecision.Applied(closed);
        }
        return new TransferDecision.Applied(RecordOutcome.save(params.paid()
                ? transfer.confirmPaid(attempt.id(), params.evidence(), now)
                : transfer.recordOutcome(attempt.id(), new ProviderOutcome.Failed(false, params.evidence()), now), uow));
    }

    /** What the ledger, or the credit that a return belongs to, has to hear about a settled transfer. */
    private static List<OutboxIntent> owed(Transfer before, Transfer after, UUID attemptId) {
        var owed = new ArrayList<OutboxIntent>();
        var refunded = after.state() != before.state();
        if (refunded) {
            owed.add(new OutboxIntent.Refund(after.id(), after.amount(), after.sourceAccountId(), LedgerKeys.refund(after.id())));
        }
        if (after.profile() == TransferProfile.RETURN && after.paid() != before.paid()) {
            owed.add(new OutboxIntent.ReturnPayoutChanged(
                    after.id(), attemptId, after.amount(), after.sourceAccountId(), after.paid(), refunded));
        }
        if (after.losses() > before.losses()) {
            owed.add(new OutboxIntent.WriteOff(after.id(), after.amount(), LedgerKeys.writeOff(attemptId, after.version())));
        } else if (after.losses() < before.losses()) {
            owed.add(new OutboxIntent.ReverseWriteOff(after.id(), after.amount(), LedgerKeys.reverseWriteOff(attemptId, after.version())));
        }
        return owed;
    }

    /** Why this attempt cannot be resolved now, or null. */
    private String obstacle(Transfer transfer, Attempt attempt, TransferAttention.Reason read, boolean paid) {
        if (attempt.state() != AttemptState.SUCCEEDED && attempt.state() != AttemptState.FAILED
                && read != TransferAttention.Reason.of(attempt)) {
            return "the provider has said something else since; look at it again";
        }
        return switch (attempt.state()) {
            case SUCCEEDED, FAILED -> "the outcome of this attempt is known: " + attempt.state();
            case DISPUTED -> {
                if (transfer.hasOpenAttempt()) {
                    yield "another provider may still pay; resolve that attempt first";
                }
                // Giving the money back now would be too much if that other provider did pay.
                yield attempt.failedAfterPaid() && !paid && transfer.attempts().stream()
                        .anyMatch(other -> other.state() == AttemptState.DISPUTED && !other.failedAfterPaid())
                        ? "another provider may have paid; resolve that attempt first"
                        : null;
            }
            case SENDING, ACCEPTED, UNKNOWN -> attempt.createdAt().plus(recoverAfter).isAfter(clock.instant())
                    ? "it may still be on its way to the provider"
                    : null;
        };
    }
}
