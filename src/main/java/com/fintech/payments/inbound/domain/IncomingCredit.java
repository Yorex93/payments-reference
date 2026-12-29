package com.fintech.payments.inbound.domain;

import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Versioned;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Inbound aggregate: one scheme notification that money arrived for {@code destinationAccountRef}.
 *
 * <p>Kept apart from outbound {@code Transfer} on purpose. A transfer is money we send, guarded
 * by a hold and a send-once attempt. A credit is money someone else already sent, guarded by
 * ingress deduplication on {@code (provider, providerRef)} and, for POS, by escrow rather than
 * an immediate spendable credit. Folding them together would let a duplicate scheme callback
 * look like an outbound retry, and it would pull market return mechanics into one state machine.
 *
 * <p>The aggregate does not branch on {@code NG}, {@code KE}, {@code EG}, or {@code ZA}. It
 * enforces the acceptance policy it was given: {@code NONE} may post straight to the
 * beneficiary; {@code MERCHANT_ACCEPTANCE} must sit in suspense until accept, reject, or
 * timeout. How a return is actually sent is a {@code ReturnStrategy} outside this type.
 *
 * <p>{@code id} is a UUIDv4 so inserts spread across Spanner splits instead of queueing on
 * a monotonic key. {@code version} is what a merchant accept and a timeout race on.
 */
public record IncomingCredit(
        UUID id,
        long version,
        IncomingCreditState state,
        Market market,
        String method,
        String provider,
        String providerRef,
        Money amount,
        Destination payer,
        String destinationAccountRef,
        String beneficiaryAccountId,
        DestinationPolicy policy,
        String escrowRef,
        CreditReturn creditReturn,
        Instant acceptanceDeadline,
        String acceptedBy,
        Instant createdAt,
        Instant updatedAt,
        ConfigStamp stamp
) implements Versioned {
    /** Stands in {@code acceptedBy} for money that left escrow because its account was found, with nobody deciding. */
    private static final String ACCOUNT_FOUND = "account-found";

    public IncomingCredit {
        if (id == null || state == null || market == null || amount == null || payer == null || stamp == null) {
            throw new IllegalArgumentException("incoming credit is incomplete");
        }
        Limits.require(method, "method", Limits.CODE);
        Limits.require(provider, "provider", Limits.CODE);
        // Refused and not cut: it tells a repeated notification from a new one.
        Limits.require(providerRef, "provider reference", Limits.IDENTIFIER);
        Limits.require(destinationAccountRef, "destination account", Limits.IDENTIFIER);
        if (createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("credit timestamps are required");
        }
        var consistent = switch (state) {
            case RECEIVED, SCREENING -> creditReturn == null;
            case CREDITED -> creditReturn == null || creditReturn.state() == CreditReturnState.CANCELLED;
            case IN_REVIEW, BLOCKED, AWAITING_ACCEPTANCE -> creditReturn == null && escrowRef != null;
            case RETURN_PENDING -> creditReturn != null && creditReturn.state() != CreditReturnState.COMPLETED
                    && creditReturn.state() != CreditReturnState.CANCELLED;
            case RETURNED -> creditReturn != null && creditReturn.state() == CreditReturnState.COMPLETED;
        };
        if (!consistent) {
            throw new IllegalStateException("a credit that is " + state + " does not fit its escrow or its return");
        }
    }

    /**
     * Rebuilds a credit from a persistence row. Adapters use this factory instead of
     * the transitions, which would emit events again.
     */
    public static IncomingCredit reconstitute(
            UUID id,
            long version,
            IncomingCreditState state,
            Market market,
            String method,
            String provider,
            String providerRef,
            Money amount,
            Destination payer,
            String destinationAccountRef,
            String beneficiaryAccountId,
            DestinationPolicy policy,
            String escrowRef,
            CreditReturn creditReturn,
            Instant acceptanceDeadline,
            String acceptedBy,
            Instant createdAt,
            Instant updatedAt,
            ConfigStamp stamp
    ) {
        return new IncomingCredit(
                id,
                version,
                state,
                market,
                method,
                provider,
                providerRef,
                amount,
                payer,
                destinationAccountRef,
                beneficiaryAccountId,
                policy,
                escrowRef,
                creditReturn,
                acceptanceDeadline,
                acceptedBy,
                createdAt,
                updatedAt,
                stamp
        );
    }

    public static Change<IncomingCredit> receive(
            Market market,
            String method,
            String provider,
            String providerRef,
            Money amount,
            Destination payer,
            String destinationAccountRef,
            ConfigStamp stamp,
            Instant now
    ) {
        var next = new IncomingCredit(
                UUID.randomUUID(), // UUIDv4 primary key; not derived from the scheme reference
                0,
                IncomingCreditState.RECEIVED,
                market,
                method,
                provider,
                providerRef,
                amount,
                payer,
                destinationAccountRef,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                stamp
        );
        return changed(next, new IncomingCreditEvent.CreditReceived(
                UUID.randomUUID(), next.id(), next.version(), now, market, method, provider, providerRef, amount));
    }

    /** Sets aside money for an account nobody has, until the account is found or staff give it back. */
    public Change<IncomingCredit> holdUnmatched(String escrowReference, Instant now) {
        ensure(state == IncomingCreditState.RECEIVED && escrowRef == null, "cannot hold as unmatched from " + state);
        var next = copy(version + 1, state, beneficiaryAccountId, policy, escrowReference, creditReturn,
                acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.Unmatched(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    /** The money is in escrow because nobody has the account it is for. */
    public boolean unmatched() {
        return state == IncomingCreditState.RECEIVED && escrowRef != null;
    }

    public Change<IncomingCredit> enterScreening(ResolvedAccount account, Instant now) {
        ensure(state == IncomingCreditState.RECEIVED, "cannot screen from " + state);
        var next = copy(
                version + 1,
                IncomingCreditState.SCREENING,
                account.beneficiaryAccountId(),
                account.policy(),
                escrowRef,
                creditReturn,
                acceptanceDeadline,
                acceptedBy,
                now
        );
        return changed(next, new IncomingCreditEvent.ScreeningStarted(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    /**
     * Posts to the spendable balance. POS and any other merchant-acceptance destination
     * cannot use this path: those funds sit in escrow until {@link #accept}.
     */
    public Change<IncomingCredit> credit(Instant now) {
        ensure(state == IncomingCreditState.SCREENING, "cannot credit from " + state);
        ensure(policy != null && policy.acceptance() == AcceptanceRequirement.NONE,
                "merchant acceptance cannot be credited directly");
        // Escrowed money needs a mark that it has been paid out, or a return would look for it there.
        var decidedBy = escrowRef != null && acceptedBy == null ? ACCOUNT_FOUND : acceptedBy;
        var next = copy(version + 1, IncomingCreditState.CREDITED, beneficiaryAccountId, policy, escrowRef, creditReturn,
                acceptanceDeadline, decidedBy, now);
        return changed(next, new IncomingCreditEvent.Credited(
                UUID.randomUUID(), next.id(), next.version(), now, amount, decidedBy));
    }

    /**
     * Parks the credit against a core-banking suspense account. The beneficiary is not
     * credited yet; {@code escrowReference} is the {@code escrow:{id}} ledger key.
     */
    public Change<IncomingCredit> awaitAcceptance(Instant deadline, String escrowReference, Instant now) {
        ensure(state == IncomingCreditState.SCREENING, "cannot await acceptance from " + state);
        ensure(policy != null && policy.acceptance() == AcceptanceRequirement.MERCHANT_ACCEPTANCE,
                "destination does not require acceptance");
        var next = copy(version + 1, IncomingCreditState.AWAITING_ACCEPTANCE, beneficiaryAccountId, policy, escrowReference, creditReturn,
                deadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.AcceptanceAwaited(
                UUID.randomUUID(), next.id(), next.version(), now, deadline));
    }

    public Change<IncomingCredit> inReview(String escrowReference, Instant now) {
        ensure(state == IncomingCreditState.SCREENING, "cannot review from " + state);
        var next = copy(version + 1, IncomingCreditState.IN_REVIEW, beneficiaryAccountId, policy, escrowReference, creditReturn,
                acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.SentToReview(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    public Change<IncomingCredit> block(String escrowReference, Instant now) {
        ensure(state == IncomingCreditState.SCREENING, "cannot block from " + state);
        var next = copy(version + 1, IncomingCreditState.BLOCKED, beneficiaryAccountId, policy, escrowReference, creditReturn,
                acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.Blocked(
                UUID.randomUUID(), next.id(), next.version(), now));
    }

    /** Screening stopped this credit, and staff have to decide what happens to it. */
    public boolean held() {
        return state == IncomingCreditState.IN_REVIEW || state == IncomingCreditState.BLOCKED;
    }

    /**
     * Staff overrule screening. The credit then continues as if screening had allowed it,
     * except that its money is already in escrow. A merchant may still have to accept.
     */
    public Change<IncomingCredit> clearHold(String actor, String reason, Instant now) {
        ensure(held(), "cannot clear a hold from " + state);
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("clearing actor is required");
        }
        var decidedBy = policy.acceptance() == AcceptanceRequirement.NONE ? actor.strip() : acceptedBy;
        var next = copy(version + 1, IncomingCreditState.SCREENING, beneficiaryAccountId, policy, escrowRef, creditReturn,
                acceptanceDeadline, decidedBy, now);
        return changed(next, new IncomingCreditEvent.HoldCleared(
                UUID.randomUUID(), next.id(), next.version(), now, reason));
    }

    /**
     * Merchant acceptance. The caller must still win the optimistic lock; this method only
     * checks that the credit is waiting. Settlement of escrow is the application's job.
     */
    public Change<IncomingCredit> accept(String actor, Instant now) {
        ensure(state == IncomingCreditState.AWAITING_ACCEPTANCE, "cannot accept from " + state);
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("accepting actor is required");
        }
        var next = copy(version + 1, IncomingCreditState.CREDITED, beneficiaryAccountId, policy, escrowRef, creditReturn,
                acceptanceDeadline, actor.strip(), now);
        return changed(next, new IncomingCreditEvent.Credited(
                UUID.randomUUID(), next.id(), next.version(), now, amount, next.acceptedBy()));
    }

    public Change<IncomingCredit> beginReturn(String reason, Instant now) {
        ensure(state == IncomingCreditState.AWAITING_ACCEPTANCE
                        || state == IncomingCreditState.CREDITED
                        || held()
                        || unmatched(),
                "cannot return from " + state);
        var begun = creditReturn == null ? CreditReturn.begin(id, amount, reason) : creditReturn.begunAgain(reason);
        var next = copy(version + 1, IncomingCreditState.RETURN_PENDING, beneficiaryAccountId, policy, escrowRef, begun,
                acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.ReturnRequested(
                UUID.randomUUID(), next.id(), next.version(), now, begun.id(), reason));
    }

    public Change<IncomingCredit> completeReturn(String mechanism, UUID returnTransferId, String schemeMessageType, String providerRef, Instant now) {
        ensure(state == IncomingCreditState.RETURN_PENDING, "cannot complete a return from " + state);
        var done = creditReturn.answered(
                CreditReturnState.COMPLETED, mechanism, returnTransferId, schemeMessageType, providerRef, null);
        var next = copy(version + 1, IncomingCreditState.RETURNED, beneficiaryAccountId, policy, escrowRef, done,
                acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.Returned(
                UUID.randomUUID(), next.id(), next.version(), now, done.id(), mechanism, returnTransferId));
    }

    public Change<IncomingCredit> markReturnSubmitted(String mechanism, UUID returnTransferId, String schemeMessageType, String providerRef, Instant now) {
        return markReturn(CreditReturnState.SUBMITTED, mechanism, returnTransferId, schemeMessageType, providerRef, null, now);
    }

    /**
     * Only for a failure that moved no money.
     *
     * @param retryAt when to try again, or null to leave it to staff
     */
    public Change<IncomingCredit> markReturnFailed(String mechanism, UUID returnTransferId, String schemeMessageType, Instant retryAt, Instant now) {
        return markReturn(CreditReturnState.FAILED, mechanism, returnTransferId, schemeMessageType, null, retryAt, now);
    }

    /** Claims the next attempt. */
    public Change<IncomingCredit> retryReturn(Instant now) {
        ensure(state == IncomingCreditState.RETURN_PENDING && creditReturn.state() == CreditReturnState.FAILED, "no failed return to retry");
        var again = creditReturn.again();
        var next = copy(version + 1, state, beneficiaryAccountId, policy, escrowRef, again, acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.ReturnRetried(
                UUID.randomUUID(), next.id(), next.version(), now, again.id(), again.attempts()));
    }

    /** A payout was paid after all, while another may still be on its way or has completed the return. */
    public Change<IncomingCredit> notePaid(UUID transferId, Instant now) {
        ensure(state == IncomingCreditState.RETURN_PENDING || state == IncomingCreditState.RETURNED, "there is no return");
        return progressed(creditReturn.withPayout(transferId, ReturnPayouts.State.PAID), state, now);
    }

    /** A payout that did not complete the return, and was thought to be paid as well, was not. */
    public Change<IncomingCredit> noteUnpaid(UUID transferId, Instant now) {
        ensure(creditReturn != null && creditReturn.payouts().paid(transferId), "it was not known to be paid");
        return progressed(creditReturn.withPayout(transferId, ReturnPayouts.State.FAILED), state, now);
    }

    /** The payout that counted did not arrive, but this one, known to be paid, did. */
    public Change<IncomingCredit> returnedBy(UUID transferId, Instant now) {
        ensure(state == IncomingCreditState.RETURNED && creditReturn.payouts().paid(transferId), "this payout did not pay the return");
        var counted = creditReturn.returnTransferId();
        var other = creditReturn.answered(CreditReturnState.COMPLETED, creditReturn.mechanism(), transferId,
                creditReturn.schemeMessageType(), transferId.toString(), null);
        return progressed(counted == null ? other : other.withPayout(counted, ReturnPayouts.State.FAILED), state, now);
    }

    /** Only for a return whose money was never taken back, because the customer had spent it. */
    public Change<IncomingCredit> cancelReturn(Instant now) {
        ensure(state == IncomingCreditState.RETURN_PENDING && creditReturn.state() == CreditReturnState.FAILED
                && creditedAccount() != null, "no return to cancel");
        return progressed(creditReturn.answered(CreditReturnState.CANCELLED, null, null, null, null, null), IncomingCreditState.CREDITED, now);
    }

    /** The payout that completed this return did not arrive, and its money is back in the return account. Staff decide. */
    public Change<IncomingCredit> reopenReturn(Instant now) {
        ensure(state == IncomingCreditState.RETURNED, "cannot reopen a return from " + state);
        return progressed(creditReturn.answered(CreditReturnState.FAILED, creditReturn.mechanism(), creditReturn.returnTransferId(),
                creditReturn.schemeMessageType(), null, null), IncomingCreditState.RETURN_PENDING, now);
    }

    private Change<IncomingCredit> progressed(CreditReturn updated, IncomingCreditState nextState, Instant now) {
        var next = copy(version + 1, nextState, beneficiaryAccountId, policy, escrowRef, updated, acceptanceDeadline, acceptedBy, now);
        return changed(next, new IncomingCreditEvent.ReturnProgressed(
                UUID.randomUUID(), next.id(), next.version(), now, updated.id(), updated.state()));
    }

    /** Stored before the return is sent, as an attempt of a transfer is. */
    public Change<IncomingCredit> sendReturn(Instant now) {
        ensure(state == IncomingCreditState.RETURN_PENDING && creditReturn.state() == CreditReturnState.FUNDING, "no return to send");
        var sending = creditReturn.sending();
        return progressed(sending, state, now);
    }

    public Change<IncomingCredit> markReturnUnknown(String mechanism, UUID returnTransferId, String schemeMessageType, String providerRef, Instant now) {
        return markReturn(CreditReturnState.UNKNOWN, mechanism, returnTransferId, schemeMessageType, providerRef, null, now);
    }

    private Change<IncomingCredit> markReturn(
            CreditReturnState returnState,
            String mechanism,
            UUID returnTransferId,
            String schemeMessageType,
            String providerRef,
            Instant retryAt,
            Instant now
    ) {
        ensure(state == IncomingCreditState.RETURN_PENDING, "return is not pending");
        var updated = creditReturn.answered(returnState, mechanism, returnTransferId, schemeMessageType, providerRef, retryAt);
        return progressed(updated, state, now);
    }

    /**
     * The account a return has to take the money back from, or null while it is still in
     * escrow and nobody has been paid.
     */
    public String creditedAccount() {
        if (escrowRef == null) {
            return beneficiaryAccountId;
        }
        return acceptedBy == null ? null : payoutAccount();
    }

    /** Who gets the money once nothing stands in the way. */
    public String payoutAccount() {
        return policy.acceptance() == AcceptanceRequirement.NONE ? beneficiaryAccountId : policy.settlementAccountRef();
    }

    private static Change<IncomingCredit> changed(IncomingCredit next, IncomingCreditEvent event) {
        return new Change<>(next, List.of(event));
    }

    private IncomingCredit copy(
            long nextVersion,
            IncomingCreditState nextState,
            String beneficiary,
            DestinationPolicy nextPolicy,
            String nextEscrow,
            CreditReturn nextReturn,
            Instant deadline,
            String actor,
            Instant now
    ) {
        return new IncomingCredit(
                id,
                nextVersion,
                nextState,
                market,
                method,
                provider,
                providerRef,
                amount,
                payer,
                destinationAccountRef,
                beneficiary,
                nextPolicy,
                nextEscrow,
                nextReturn,
                deadline,
                actor,
                createdAt,
                now,
                stamp
        );
    }

    private static void ensure(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
