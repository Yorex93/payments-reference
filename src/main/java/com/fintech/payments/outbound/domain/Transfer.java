package com.fintech.payments.outbound.domain;

import java.time.Duration;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import com.fintech.payments.shared.Versioned;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Outbound aggregate. One transfer is one caller instruction to move {@code amount} from
 * {@code sourceAccountId} to {@code destination}.
 *
 * <p>It is not an {@code IncomingCredit}. Outbound money is a hold that is captured or
 * released; inbound money is a credit or an escrow. Sharing one aggregate would force the
 * send-once fence and the ingress dedupe key into the same lifecycle, and it would make
 * the two contexts depend on each other. A Nigeria return is a <em>new</em> transfer with
 * {@link com.fintech.payments.shared.TransferProfile#RETURN}, created by that market's
 * adapter, not a state of the original credit.
 *
 * <p>Market scheme rules are not branches here. {@code market} and {@code destination}
 * travel with the transfer so routing and the provider port can see them; the aggregate
 * only checks that a transition is legal for every market. {@code providerReference} is
 * <em>our</em> reference, minted once at {@link #receive} and handed to every attempt.
 * The scheme's own reference lives on the {@link Attempt}.
 *
 * <p>{@code id} is a random UUIDv4 ({@link UUID#randomUUID()}). Sequential keys hotspot a
 * single Spanner split; these identifiers stay usable as primary keys if the in-memory
 * store is replaced. {@code version} is the optimistic-lock token.
 *
 * <p>Every transition returns a {@link Change}: the next state plus the
 * {@link TransferEvent} that explains it.
 */
public record Transfer(
        UUID id,
        long version,
        TransferState state,
        String callerId,
        IdempotencyKey idempotencyKey,
        UUID paymentIntentId,
        Market market,
        String channel,
        TransferProfile profile,
        Money amount,
        Destination destination,
        String sourceAccountId,
        String providerReference,
        ConfigStamp configStamp,
        List<Attempt> attempts,
        Instant createdAt,
        Instant updatedAt,
        String failureReason,
        Instant nextStatusCheckAt
) implements Versioned {
    private static final Duration FIRST_CHECK = Duration.ofSeconds(5);
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(30);

    public Transfer {
        if (id == null || state == null || market == null || profile == null || amount == null || destination == null) {
            throw new IllegalArgumentException("transfer is incomplete");
        }
        Limits.require(callerId, "caller", Limits.IDENTIFIER);
        Limits.require(sourceAccountId, "source account", Limits.IDENTIFIER);
        Limits.require(channel, "channel", Limits.CHANNEL);
        Limits.require(providerReference, "provider reference", Limits.CODE);
        if (idempotencyKey == null || configStamp == null || createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("transfer metadata is required");
        }
        attempts = List.copyOf(attempts);
        // Send-once fence: SENDING, ACCEPTED, and UNKNOWN are all open. A second attempt
        // would be a second debit at a provider that may already have the first.
        var open = attempts.stream().filter(Attempt::open).count();
        if (open > 1) {
            throw new IllegalStateException("at most one open attempt is allowed");
        }
        if (open == 1 && settled(state)) {
            throw new IllegalStateException("a transfer is not " + state + " while a provider may still pay it");
        }
    }

    /**
     * Rebuilds a transfer from a persistence row. The factory exists so a persistence
     * adapter can rehydrate the aggregate without inventing a second constructor path
     * that skips the send-once fence.
     */
    public static Transfer reconstitute(
            UUID id,
            long version,
            TransferState state,
            String callerId,
            IdempotencyKey idempotencyKey,
            UUID paymentIntentId,
            Market market,
            String channel,
            TransferProfile profile,
            Money amount,
            Destination destination,
            String sourceAccountId,
            String providerReference,
            ConfigStamp configStamp,
            List<Attempt> attempts,
            Instant createdAt,
            Instant updatedAt,
            String failureReason,
            Instant nextStatusCheckAt
    ) {
        return new Transfer(
                id,
                version,
                state,
                callerId,
                idempotencyKey,
                paymentIntentId,
                market,
                channel,
                profile,
                amount,
                destination,
                sourceAccountId,
                providerReference,
                configStamp,
                attempts,
                createdAt,
                updatedAt,
                failureReason,
                nextStatusCheckAt
        );
    }

    public static Change<Transfer> receive(
            UUID paymentIntentId,
            String callerId,
            IdempotencyKey idempotencyKey,
            Market market,
            String channel,
            TransferProfile profile,
            Money amount,
            Destination destination,
            String sourceAccountId,
            ConfigStamp stamp,
            Instant now
    ) {
        var next = new Transfer(
                UUID.randomUUID(), // UUIDv4: non-monotonic, safe as a Spanner primary key
                0,
                TransferState.RECEIVED,
                callerId,
                idempotencyKey,
                paymentIntentId,
                market,
                channel,
                profile,
                amount,
                destination,
                sourceAccountId,
                UUID.randomUUID().toString(), // our provider reference, stable across failover attempts
                stamp,
                List.of(),
                now,
                now,
                null,
                null
        );
        return changed(next, new TransferEvent.TransferReceived(
                UUID.randomUUID(), next.id(), next.version(), now, paymentIntentId, market, profile, amount));
    }

    public boolean hasOpenAttempt() {
        return attempts.stream().anyMatch(Attempt::open);
    }

    public Optional<Attempt> openAttempt() {
        return attempts.stream().filter(Attempt::open).findFirst();
    }

    public Attempt attempt(UUID attemptId) {
        return attempts.stream()
                .filter(attempt -> attempt.id().equals(attemptId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown attempt " + attemptId));
    }

    /** A provider says it paid although it had reported a failure, and nobody has settled which is true. */
    public boolean disputed() {
        return disputed(attempts);
    }

    private static boolean disputed(List<Attempt> attempts) {
        return attempts.stream().anyMatch(attempt -> attempt.state() == AttemptState.DISPUTED);
    }

    /** Funds are held, a provider is needed, and no attempt could still move the money or may have done so. */
    public boolean readyToSend() {
        return profile != TransferProfile.INTERNAL && !hasOpenAttempt() && !disputed() && switch (state) {
            case FUNDS_RESERVED, SUBMITTED, PENDING, UNKNOWN -> true;
            case RECEIVED, VALIDATED, COMPLETED, FAILED, REJECTED, FUNDS_RELEASED -> false;
        };
    }

    /** No provider may still pay it, and its money has not moved on. A book transfer has no provider. */
    public boolean canBeGivenUp() {
        return readyToSend() || (profile == TransferProfile.INTERNAL && state == TransferState.FUNDS_RESERVED);
    }

    public Attempt latestAttempt() {
        if (attempts.isEmpty()) {
            throw new IllegalStateException("transfer has no attempts");
        }
        return attempts.getLast();
    }

    public Change<Transfer> validate(Instant now) {
        ensure(state == TransferState.RECEIVED, "cannot validate from " + state);
        var next = transition(TransferState.VALIDATED, failureReason, null, now);
        return changed(next, new TransferEvent.TransferValidated(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    public Change<Transfer> reserveFunds(Instant now) {
        ensure(state == TransferState.VALIDATED, "cannot reserve funds from " + state);
        var next = transition(TransferState.FUNDS_RESERVED, failureReason, null, now);
        return changed(next, new TransferEvent.FundsReserved(
                UUID.randomUUID(), next.id(), next.version(), now, amount));
    }

    public Change<Transfer> reject(String reason, Instant now) {
        ensure(state == TransferState.RECEIVED || state == TransferState.VALIDATED, "cannot reject from " + state);
        var next = transition(TransferState.REJECTED, reason, null, now);
        return changed(next, new TransferEvent.TransferRejected(
                UUID.randomUUID(), next.id(), next.version(), now, reason));
    }

    /**
     * Opens the single in-flight attempt in {@link AttemptState#SENDING} before any provider
     * call. {@code SENDING} is the fence: crash, timeout, and {@code UNKNOWN} all leave the
     * attempt open, so a retry cannot start a second provider send.
     */
    public Change<Transfer> beginAttempt(RoutingDecision decision, Instant now) {
        if (hasOpenAttempt()) {
            throw new IllegalStateException("send-once fence: an attempt is already open");
        }
        ensure(state == TransferState.FUNDS_RESERVED
                        || state == TransferState.SUBMITTED
                        || state == TransferState.PENDING
                        || state == TransferState.UNKNOWN,
                "cannot send from " + state);
        var attempt = new Attempt(
                UUID.randomUUID(),
                attempts.size() + 1,
                decision.providerCode(),
                AttemptState.SENDING,
                null,
                null,
                now,
                now
        );
        var nextAttempts = new ArrayList<>(attempts);
        nextAttempts.add(attempt);
        var next = copy(
                version + 1,
                TransferState.SUBMITTED,
                nextAttempts,
                now,
                failureReason,
                null
        );
        return changed(next, new TransferEvent.AttemptStarted(
                UUID.randomUUID(), next.id(), next.version(), now, attempt.id(), attempt.sequence(), decision));
    }

    /** What follows from an answer is decided here only, so no caller can complete a payment on a vague one. */
    public Change<Transfer> recordOutcome(UUID attemptId, ProviderOutcome outcome, Instant now) {
        return switch (outcome) {
            case ProviderOutcome.Succeeded succeeded -> record(
                    attemptId, AttemptState.SUCCEEDED, outcome, succeeded.providerRef(), TransferState.COMPLETED, null, now);
            case ProviderOutcome.Accepted accepted -> record(
                    attemptId, AttemptState.ACCEPTED, outcome, accepted.providerRef(), TransferState.PENDING, null, now);
            // Closes the attempt, so another may start. Only a provider sure that no money moved gets here.
            // While a dispute is open another provider may have paid, so then the hold is not free.
            case ProviderOutcome.Failed failed when !failed.moneyMoved() -> record(
                    attemptId, AttemptState.FAILED, outcome, null, disputed() ? TransferState.UNKNOWN : state, failed.reason(), now);
            // The money may have moved: the hold stays and no other provider is tried.
            case ProviderOutcome.Failed failed -> record(
                    attemptId, AttemptState.UNKNOWN, outcome, null, TransferState.UNKNOWN, failed.reason(), now);
            // Not knowing takes back nothing that the provider has said about the money.
            case ProviderOutcome.Unknown unknown -> record(
                    attemptId, AttemptState.UNKNOWN, attempt(attemptId).failedWithMoneyGone() ? attempt(attemptId).outcome() : outcome, null, TransferState.UNKNOWN, unknown.reason(), now);
        };
    }

    /** A person found out that it was paid. The outcome keeps the evidence beside the provider's own reference. */
    public Change<Transfer> confirmPaid(UUID attemptId, String evidence, Instant now) {
        var known = attempt(attemptId).providerRef();
        return record(attemptId, AttemptState.SUCCEEDED, new ProviderOutcome.Succeeded(evidence),
                known == null ? evidence : known, TransferState.COMPLETED, null, now);
    }

    private Change<Transfer> record(
            UUID attemptId,
            AttemptState attemptState,
            ProviderOutcome outcome,
            String providerRef,
            TransferState transferState,
            String reason,
            Instant now
    ) {
        Attempt recorded = null;
        var updated = new ArrayList<Attempt>(attempts.size());
        for (var attempt : attempts) {
            if (attempt.id().equals(attemptId)) {
                recorded = attempt.withOutcome(attemptState, outcome, providerRef, now);
                updated.add(recorded);
            } else {
                updated.add(attempt);
            }
        }
        if (recorded == null) {
            throw new IllegalArgumentException("attempt " + attemptId + " is not on this transfer");
        }
        var nextReason = switch (transferState) {
            case FAILED, UNKNOWN, REJECTED, FUNDS_RELEASED -> reason == null ? failureReason : reason;
            case RECEIVED, VALIDATED, FUNDS_RESERVED, SUBMITTED, PENDING, COMPLETED -> null;
        };
        var next = copy(
                version + 1,
                transferState,
                updated,
                now,
                nextReason,
                nextCheck(transferState, recorded, disputed(updated), now)
        );
        return changed(next, outcomeEvent(next, recorded, reason, now));
    }

    private static TransferEvent outcomeEvent(Transfer next, Attempt attempt, String reason, Instant now) {
        return switch (attempt.state()) {
            case SUCCEEDED -> new TransferEvent.TransferCompleted(
                    UUID.randomUUID(), next.id(), next.version(), now, next.amount(), attempt.id());
            case ACCEPTED -> new TransferEvent.AttemptAccepted(
                    UUID.randomUUID(), next.id(), next.version(), now, attempt.id(), attempt.providerCode(), attempt.providerRef());
            case FAILED -> new TransferEvent.AttemptFailed(
                    UUID.randomUUID(), next.id(), next.version(), now, attempt.id(), attempt.providerCode(), reason);
            case UNKNOWN -> new TransferEvent.OutcomeUnknown(
                    UUID.randomUUID(), next.id(), next.version(), now, attempt.id(), attempt.providerCode(), reason);
            case SENDING, DISPUTED -> throw new IllegalArgumentException(attempt.state() + " is not a provider outcome");
        };
    }

    /**
     * Puts a contradiction on record: this attempt was closed as failed, and its provider now
     * says it may have paid. The transfer itself does not change, because its money has been
     * released or has gone another way, but nothing more is sent.
     */
    public Change<Transfer> dispute(UUID attemptId, ProviderOutcome outcome, String providerRef, Instant now) {
        var failed = attempt(attemptId);
        ensure(failed.state() == AttemptState.FAILED ? outcome.mayHavePaid()
                        : settled() && outcome instanceof ProviderOutcome.Failed(var moneyMoved, _) && !moneyMoved,
                "this does not contradict an attempt that is " + failed.state());
        var updated = replace(failed.withOutcome(AttemptState.DISPUTED, outcome, providerRef, now));
        var next = copy(version + 1, state, updated, now, failureReason, nextStatusCheckAt);
        return changed(next, new TransferEvent.OutcomeDisputed(
                UUID.randomUUID(), next.id(), next.version(), now, attemptId, failed.providerCode()));
    }

    /**
     * Closes a dispute on a transfer whose own money is settled already. If the beneficiary was paid as
     * well, that is one of the {@link #losses}, and getting it back is for staff to arrange.
     */
    public Change<Transfer> resolveDispute(UUID attemptId, boolean paid, String evidence, Instant now) {
        var disputed = attempt(attemptId);
        ensure(disputed.state() == AttemptState.DISPUTED, "cannot resolve an attempt that is " + disputed.state());
        ensure(settled(), "the money of a " + state + " transfer is still held");
        var outcome = paid ? new ProviderOutcome.Succeeded(evidence) : new ProviderOutcome.Failed(false, evidence);
        var updated = replace(disputed.withOutcome(paid ? AttemptState.SUCCEEDED : AttemptState.FAILED, outcome, disputed.providerRef(), now));
        // The hold was captured for a payment that did not arrive, so the customer gets the money back,
        // unless another provider did pay.
        var refunded = state == TransferState.COMPLETED && updated.stream().noneMatch(Attempt::countsAsPaid);
        var next = copy(version + 1, refunded ? TransferState.FUNDS_RELEASED : state, updated, now,
                refunded ? "FAILED_AFTER_PAID" : failureReason, nextStatusCheckAt);
        return changed(next, new TransferEvent.DisputeResolved(
                UUID.randomUUID(), next.id(), next.version(), now, attemptId, disputed.providerCode(), paid, evidence));
    }

    /** Whether the beneficiary has the money, as far as the books assume. */
    public boolean paid() {
        return attempts.stream().anyMatch(Attempt::countsAsPaid);
    }

    /**
     * How many payments providers made for this transfer that nobody was charged for. For a payout of a
     * return the first one is not counted here: its credit knows whether it was the return or a loss.
     */
    public int losses() {
        var paid = (int) attempts.stream().filter(Attempt::countsAsPaid).count();
        return switch (profile) {
            case CUSTOMER, TREASURY -> state == TransferState.COMPLETED ? paid - 1 : paid;
            case RETURN -> Math.max(0, paid - 1);
            case INTERNAL -> 0;
        };
    }

    /** The hold has been captured or is being given back, so no answer can change where it goes. */
    public boolean settled() {
        return settled(state);
    }

    private static boolean settled(TransferState state) {
        return switch (state) {
            case COMPLETED, FAILED, FUNDS_RELEASED, REJECTED -> true;
            case RECEIVED, VALIDATED, FUNDS_RESERVED, SUBMITTED, PENDING, UNKNOWN -> false;
        };
    }

    private List<Attempt> replace(Attempt changed) {
        return attempts.stream().map(attempt -> attempt.id().equals(changed.id()) ? changed : attempt).toList();
    }

    public Change<Transfer> fail(String reason, Instant now) {
        ensure(state == TransferState.SUBMITTED
                        || state == TransferState.PENDING
                        || state == TransferState.UNKNOWN
                        || state == TransferState.FUNDS_RESERVED,
                "cannot fail from " + state);
        var next = transition(TransferState.FAILED, reason, null, now);
        return changed(next, new TransferEvent.TransferFailed(
                UUID.randomUUID(), next.id(), next.version(), now, reason));
    }

    /**
     * Hold release is a state of its own, and only from {@code FAILED}. {@code UNKNOWN}
     * never reaches here: the money might already be at the provider.
     */
    public Change<Transfer> releaseFunds(Instant now) {
        ensure(state == TransferState.FAILED, "funds are released only after FAILED");
        var next = transition(TransferState.FUNDS_RELEASED, failureReason, null, now);
        return changed(next, new TransferEvent.FundsReleased(
                UUID.randomUUID(), next.id(), next.version(), now, amount));
    }

    /**
     * Book transfer inside the institution. There is no scheme and therefore no attempt;
     * inventing one would trip the send-once fence and invite a failover that has nowhere to go.
     */
    public Change<Transfer> completeInternal(Instant now) {
        ensure(profile == TransferProfile.INTERNAL, "only an internal transfer completes without a provider");
        ensure(state == TransferState.FUNDS_RESERVED, "cannot complete internal from " + state);
        ensure(attempts.isEmpty(), "internal transfer must not have a provider attempt");
        var next = transition(TransferState.COMPLETED, null, null, now);
        return changed(next, new TransferEvent.TransferCompleted(
                UUID.randomUUID(), next.id(), next.version(), now, amount, null));
    }

    /** Asked, and nothing new was learned. */
    public Change<Transfer> noteStatusCheck(Instant now) {
        ensure(state == TransferState.UNKNOWN || state == TransferState.PENDING, "no status check from " + state);
        var next = copy(version + 1, state, attempts, now, failureReason,
                nextCheck(state, openAttempt().orElseGet(this::latestAttempt), disputed(), now));
        return changed(next, new TransferEvent.StatusChecked(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    /**
     * The longer an attempt has been waiting, the longer until the next question: a new one may
     * answer in seconds, a batch scheme takes days. A closed attempt leaves the next send due,
     * unless a dispute forbids it.
     */
    private static Instant nextCheck(TransferState state, Attempt attempt, boolean disputed, Instant now) {
        if (state != TransferState.PENDING && state != TransferState.UNKNOWN) {
            return null;
        }
        if (!attempt.open() && !disputed) {
            return now;
        }
        var wait = Duration.between(attempt.createdAt(), now).dividedBy(2);
        if (wait.compareTo(FIRST_CHECK) < 0) {
            wait = FIRST_CHECK;
        }
        return now.plus(wait.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait);
    }

    private static Change<Transfer> changed(Transfer next, TransferEvent event) {
        return new Change<>(next, List.of(event));
    }

    private Transfer transition(TransferState next, String reason, Instant nextCheck, Instant now) {
        return copy(version + 1, next, attempts, now, reason, nextCheck);
    }

    private Transfer copy(
            long nextVersion,
            TransferState nextState,
            List<Attempt> nextAttempts,
            Instant now,
            String reason,
            Instant nextCheck
    ) {
        return new Transfer(
                id,
                nextVersion,
                nextState,
                callerId,
                idempotencyKey,
                paymentIntentId,
                market,
                channel,
                profile,
                amount,
                destination,
                sourceAccountId,
                providerReference,
                configStamp,
                nextAttempts,
                createdAt,
                now,
                reason,
                nextCheck
        );
    }

    private static void ensure(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
