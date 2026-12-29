package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.command.CompleteInternalTransfer;
import com.fintech.payments.outbound.app.command.CreateTransfer;
import com.fintech.payments.outbound.app.command.ExpireIntent;
import com.fintech.payments.outbound.app.command.FailTransfer;
import com.fintech.payments.outbound.app.command.NoteStatusCheck;
import com.fintech.payments.outbound.app.command.RecordOutcome;
import com.fintech.payments.outbound.app.command.RejectTransfer;
import com.fintech.payments.outbound.app.command.ReleaseFunds;
import com.fintech.payments.outbound.app.command.ReleaseUnusedHold;
import com.fintech.payments.outbound.app.command.ReserveFunds;
import com.fintech.payments.outbound.app.command.ResolveAttempt;
import com.fintech.payments.outbound.app.command.StartAttempt;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.PaymentIntentState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxDrainer;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.providers.spi.OutboundProviderRegistry;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.runtime.BulkheadRejectedException;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DetachedProviderCall;
import com.fintech.payments.runtime.ProviderTimeoutException;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;


/**
 * Moves a transfer from one consistency point to the next. Every write is a command with
 * its own commit; screening, ledger, and provider calls happen here, between commands.
 * Because each step starts from the saved state, {@link #recover} can continue a transfer
 * after a crash at any point.
 *
 * <ul>
 *   <li>The hold is confirmed by the ledger before {@code FUNDS_RESERVED} is saved.</li>
 *   <li>The {@code SENDING} attempt is saved before the provider is called, and only the
 *       worker whose {@link StartAttempt} succeeded may call it.</li>
 *   <li>An open attempt is asked about, never sent again.</li>
 *   <li>Another provider is tried only after a failure that moved no money.</li>
 * </ul>
 */
public final class TransferFlow {
    private final Commands commands;
    private final PaymentIntentRepository intents;
    private final TransferRepository transfers;
    private final OutboundRouting routing;
    private final OutboundProviderRegistry providers;
    private final CoreBankingPort ledger;
    private final OutboxDrainer drainer;
    private final ScreeningPort screening;
    private final VirtualAccountDirectoryPort accounts;
    private final Clock clock;
    private final Duration recoverAfter;
    private final Duration sendWithin;
    private final Duration giveUpAfter;
    private final ConcurrentHashMap<UUID, DetachedProviderCall.Handle<Transfer>> detached = new ConcurrentHashMap<>();

    private final ExpireIntent expireIntent;
    private final CreateTransfer createTransfer;
    private final RejectTransfer rejectTransfer;
    private final ReserveFunds reserveFunds;
    private final ReleaseUnusedHold releaseUnusedHold;
    private final StartAttempt startAttempt;
    private final RecordOutcome recordOutcome;
    private final ResolveAttempt resolveAttempt;
    private final NoteStatusCheck noteStatusCheck;
    private final CompleteInternalTransfer completeInternal;
    private final FailTransfer failTransfer;
    private final ReleaseFunds releaseFunds;

    /**
     * @param recoverAfter how long a transfer must be idle before {@link #recover} touches it.
     *                     Keep it longer than the slowest provider timeout, or recovery may
     *                     ask about a payment that is still being sent.
     * @param sendWithin   how old a stored attempt may be when it is sent. With the longest provider
     *                     call added it must stay within {@code recoverAfter}
     * @param giveUpAfter  a transfer is not sent after this, to a provider or to an account of ours, because nobody
     *                     expects it any more
     */
    public TransferFlow(
            Commands commands,
            PaymentIntentRepository intents,
            TransferRepository transfers,
            OutboundRouting routing,
            OutboundProviderRegistry providers,
            CoreBankingPort ledger,
            OutboxDrainer drainer,
            ScreeningPort screening,
            VirtualAccountDirectoryPort accounts,
            Clock clock,
            Duration recoverAfter,
            Duration sendWithin,
            Duration giveUpAfter
    ) {
        this.commands = commands;
        this.intents = intents;
        this.transfers = transfers;
        this.routing = routing;
        this.providers = providers;
        this.ledger = ledger;
        this.drainer = drainer;
        this.screening = screening;
        this.accounts = accounts;
        this.sendWithin = sendWithin;
        this.giveUpAfter = giveUpAfter;
        this.clock = clock;
        this.recoverAfter = recoverAfter;
        this.expireIntent = new ExpireIntent(intents, clock);
        this.createTransfer = new CreateTransfer(intents, transfers, clock);
        this.rejectTransfer = new RejectTransfer(transfers, clock);
        this.reserveFunds = new ReserveFunds(transfers, clock);
        this.releaseUnusedHold = new ReleaseUnusedHold(transfers);
        this.startAttempt = new StartAttempt(transfers, clock);
        this.recordOutcome = new RecordOutcome(transfers, clock);
        this.resolveAttempt = new ResolveAttempt(transfers, clock, recoverAfter);
        this.noteStatusCheck = new NoteStatusCheck(transfers, clock);
        this.completeInternal = new CompleteInternalTransfer(transfers, clock);
        this.failTransfer = new FailTransfer(transfers, clock);
        this.releaseFunds = new ReleaseFunds(transfers, clock);
    }

    /**
     * @param userWaitBudget how long to wait for the provider, or null to wait until it
     *                       answers. When it runs out the call continues in the background.
     */
    public Transfer confirm(ConfirmCommand request, Duration userWaitBudget, Caller caller) {
        var overdue = intents.find(request.intentId()).filter(intent -> intent.overdue(clock.instant()));
        if (overdue.isPresent()
                && run(expireIntent, request.intentId(), caller).state() == PaymentIntentState.EXPIRED) {
            throw new QuoteNotUsableException("payment intent has expired");
        }
        var result = run(createTransfer, request, caller);
        return result.created() ? reserve(result.transfer(), userWaitBudget, caller) : result.transfer();
    }

    /** Applies an answer that arrived by callback, then fails over or gives up if it has to. */
    public Transfer applyOutcome(UUID transferId, UUID attemptId, ProviderOutcome outcome, Caller caller) {
        var recorded = run(recordOutcome, new RecordOutcome.Params(transferId, attemptId, outcome), caller);
        return recorded.readyToSend() ? send(recorded, null, caller) : recorded;
    }

    /** Applies what staff found out about an attempt, then fails over or gives up if it has to. */
    public TransferDecision resolveAttempt(ResolveAttemptCommand request, Caller caller) {
        var decision = run(resolveAttempt, new ResolveAttempt.Params(
                request.transferId(), request.attemptId(), request.read(), request.paid(), request.evidence()), caller);
        return decision instanceof TransferDecision.Applied(var transfer) && transfer.readyToSend()
                ? new TransferDecision.Applied(send(transfer, null, caller))
                : decision;
    }

    public Transfer checkStatus(UUID transferId, Caller caller) {
        var transfer = transfers.get(transferId);
        return switch (transfer.state()) {
            case UNKNOWN, PENDING -> {
                if (transfer.hasOpenAttempt()) {
                    yield askProvider(transfer, caller);
                }
                // A dispute is for staff to settle: nobody is left to ask, and nothing may be sent.
                yield transfer.disputed() ? run(noteStatusCheck, transferId, caller) : send(transfer, null, caller);
            }
            case RECEIVED, VALIDATED, FUNDS_RESERVED, SUBMITTED, COMPLETED, FAILED, FUNDS_RELEASED, REJECTED -> transfer;
        };
    }

    /** Continues a transfer whose worker died between two steps. Recently changed ones are left alone. */
    public Transfer recover(UUID transferId, Caller caller) {
        var transfer = transfers.get(transferId);
        if (transfer.updatedAt().plus(recoverAfter).isAfter(clock.instant())) {
            return transfer;
        }
        return switch (transfer.state()) {
            case VALIDATED -> reserve(transfer, null, caller);
            case FUNDS_RESERVED -> continueReserved(transfer, null, caller);
            case SUBMITTED -> transfer.hasOpenAttempt() ? askProvider(transfer, caller) : send(transfer, null, caller);
            case FAILED -> release(transfer, caller);
            case UNKNOWN, PENDING -> checkStatus(transferId, caller);
            case RECEIVED, COMPLETED, FUNDS_RELEASED, REJECTED -> transfer;
        };
    }

    /** Waits for a background provider call to finish applying its outcome. */
    public Transfer awaitDetached(UUID transferId) {
        var handle = detached.get(transferId);
        return handle == null ? transfers.get(transferId) : handle.join();
    }

    /** Does nothing unless the transfer was rejected. */
    public void releaseUnusedHold(UUID transferId, Caller caller) {
        run(releaseUnusedHold, transferId, caller);
    }

    private Transfer reserve(Transfer transfer, Duration userWaitBudget, Caller caller) {
        var holdKey = LedgerKeys.hold(transfer.id());
        // A hold that already exists means an earlier run passed these checks and then died.
        if (ledger.find(holdKey).isEmpty()) {
            if (tooOld(transfer)) {
                return run(rejectTransfer, new RejectTransfer.Params(transfer.id(), "NOT_STARTED_IN_TIME"), caller);
            }
            var refusal = refusal(transfer);
            if (refusal != null) {
                return run(rejectTransfer, new RejectTransfer.Params(transfer.id(), refusal), caller);
            }
            try {
                ledger.reserveHold(holdKey, transfer.id(), transfer.amount(), transfer.sourceAccountId());
            } catch (FundsRefusedException refused) {
                return run(rejectTransfer, new RejectTransfer.Params(transfer.id(), refused.reason()), caller);
            }
        }
        var reserved = run(reserveFunds, transfer.id(), caller);
        if (reserved.state() == TransferState.REJECTED) {
            // Another worker rejected it while this one was placing the hold.
            run(releaseUnusedHold, transfer.id(), caller);
        }
        return reserved.state() == TransferState.FUNDS_RESERVED
                ? continueReserved(reserved, userWaitBudget, caller)
                : reserved;
    }

    private String refusal(Transfer transfer) {
        var advice = screening.screenOutbound(transfer.id(), transfer.amount(), transfer.market());
        if (advice == ScreeningAdvice.BLOCK || advice == ScreeningAdvice.CHALLENGE) {
            return "SCREENING_" + advice.name();
        }
        if (transfer.profile() == TransferProfile.INTERNAL) {
            var recipient = accounts.resolve(transfer.destination());
            if (recipient.isEmpty()) {
                return "RECIPIENT_NOT_OURS";
            }
            return recipient.get().needsAcceptance() ? "RECIPIENT_MUST_ACCEPT" : null;
        }
        var routable = intents.get(transfer.paymentIntentId()).routeAvailable() && routing.next(transfer).isPresent();
        return routable ? null : "NO_ROUTE";
    }

    private Transfer continueReserved(Transfer transfer, Duration userWaitBudget, Caller caller) {
        if (transfer.profile() == TransferProfile.INTERNAL && tooOld(transfer)) {
            return giveUp(transfer, "NOT_STARTED_IN_TIME", caller);
        }
        return transfer.profile() == TransferProfile.INTERNAL
                ? run(completeInternal, new CompleteInternalTransfer.Params(transfer.id(),
                        accounts.resolve(transfer.destination()).map(ResolvedAccount::payoutAccount).orElse(null)), caller)
                : send(transfer, userWaitBudget, caller);
    }

    private Transfer send(Transfer transfer, Duration userWaitBudget, Caller caller) {
        var seen = transfer.attempts().size();
        var route = tooOld(transfer) ? Optional.<RoutingDecision>empty() : routing.next(transfer);
        if (route.isEmpty()) {
            return giveUp(transfer, lastFailure(transfer), caller);
        }
        // Not drained: nothing here is owed to the ledger, and it would delay the provider call.
        var started = commands.run(startAttempt, new StartAttempt.Params(transfer.id(), seen, route.get()), caller);
        if (started.isEmpty()) {
            return transfers.get(transfer.id());
        }
        var sending = started.get();
        return userWaitBudget == null
                ? submitAndApply(sending, caller)
                : submitInBackground(sending, userWaitBudget, caller);
    }

    private Transfer giveUp(Transfer transfer, String reason, Caller caller) {
        var failed = run(failTransfer, new FailTransfer.Params(transfer.id(), transfer.attempts().size(), reason), caller);
        return failed.state() == TransferState.FAILED ? release(failed, caller) : failed;
    }

    private boolean tooOld(Transfer transfer) {
        return !transfer.createdAt().plus(giveUpAfter).isAfter(clock.instant());
    }

    private Transfer submitAndApply(Transfer sending, Caller caller) {
        return applyOutcome(sending.id(), sending.latestAttempt().id(), submit(sending), caller);
    }

    private Transfer submitInBackground(Transfer sending, Duration userWaitBudget, Caller caller) {
        var handle = DetachedProviderCall.start(() -> submitAndApply(sending, caller));
        detached.put(sending.id(), handle);
        var _ = handle.future().whenComplete((_, failure) -> detached.remove(sending.id(), handle));
        try {
            return handle.await(userWaitBudget);
        } catch (TimeoutException timeout) {
            return transfers.get(sending.id());
        }
    }

    private ProviderOutcome submit(Transfer sending) {
        var attempt = sending.latestAttempt();
        // Only this worker may send this attempt, so if it woke up too late the payment surely did not leave.
        // Recovery may already have asked the provider, heard of no such payment, and sent another.
        if (attempt.createdAt().plus(sendWithin).isBefore(clock.instant())) {
            return new ProviderOutcome.Failed(false, "NOT_SENT_IN_TIME");
        }
        ProviderOutcome outcome;
        try {
            outcome = providers.require(attempt.providerCode()).submit(new ProviderSubmit(
                    sending.providerReference(),
                    sending.id(),
                    attempt.id(),
                    sending.amount(),
                    sending.destination(),
                    sending.market()
            ));
        } catch (BulkheadRejectedException rejected) {
            // The call never left, so no money moved and another provider may be tried.
            return new ProviderOutcome.Failed(false, "PROVIDER_BULKHEAD_EXHAUSTED");
        } catch (RuntimeException exception) {
            // The request may have reached the scheme before this failed.
            outcome = unanswered(exception);
        }
        routing.observed(sending, attempt.providerCode(), outcome);
        return outcome;
    }

    /** Names the kind of error only: a client's message may quote the request, with account numbers in it. */
    private static ProviderOutcome unanswered(RuntimeException failure) {
        return new ProviderOutcome.Unknown(failure instanceof ProviderTimeoutException
                ? "PROVIDER_TIMEOUT"
                : "PROVIDER_ERROR " + failure.getClass().getSimpleName());
    }

    private ProviderOutcome query(Transfer transfer, Attempt attempt) {
        try {
            return providers.require(attempt.providerCode())
                    .statusQuery(new ProviderStatusQuery(transfer.providerReference(), attempt.providerRef()));
        } catch (BulkheadRejectedException rejected) {
            throw rejected; // never asked, so it stays due
        } catch (RuntimeException exception) {
            return unanswered(exception);
        }
    }

    private Transfer askProvider(Transfer transfer, Caller caller) {
        var attempt = transfer.openAttempt().orElseThrow();
        var outcome = query(transfer, attempt);
        var nothingNew = switch (outcome) {
            case ProviderOutcome.Unknown _ -> transfer.state() != TransferState.SUBMITTED;
            case ProviderOutcome.Accepted _ -> transfer.state() == TransferState.PENDING;
            case ProviderOutcome.Succeeded _, ProviderOutcome.Failed _ -> false;
        };
        if (nothingNew) {
            return run(noteStatusCheck, transfer.id(), caller);
        }
        return applyOutcome(transfer.id(), attempt.id(), outcome, caller);
    }

    private Transfer release(Transfer failed, Caller caller) {
        drainer.drain();
        // The release is delivered by the relay. Until the ledger has it, stay FAILED and let recovery return.
        return ledger.find(LedgerKeys.release(failed.id())).isPresent() ? run(releaseFunds, failed.id(), caller) : failed;
    }

    private static String lastFailure(Transfer transfer) {
        return !transfer.attempts().isEmpty() && transfer.latestAttempt().outcome() instanceof ProviderOutcome.Failed(_, var reason)
                ? reason
                : "NO_ROUTE";
    }

    private <P, R> R run(Command<P, R> command, P params, Caller caller) {
        var result = commands.run(command, params, caller);
        drainer.drain();
        return result;
    }
}
