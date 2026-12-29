package com.fintech.payments.inbound.app;

import com.fintech.payments.inbound.app.command.AcceptCredit;
import com.fintech.payments.inbound.app.command.AwaitAcceptance;
import com.fintech.payments.inbound.app.command.BlockCredit;
import com.fintech.payments.inbound.app.command.CreditBeneficiary;
import com.fintech.payments.inbound.app.command.HoldUnmatched;
import com.fintech.payments.inbound.app.command.MatchAccount;
import com.fintech.payments.inbound.app.command.ReceiveCredit;
import com.fintech.payments.inbound.app.command.RecordInternalCredit;
import com.fintech.payments.inbound.app.command.ReleaseHeldCredit;
import com.fintech.payments.inbound.app.command.SendToReview;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.InternalCreditNotice;
import com.fintech.payments.ports.InternalCreditPort;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.OutboxDrainer;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.RefusedRequestException;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * Moves an incoming credit from one consistency point to the next. Every write is a command
 * with its own commit; account lookup, screening, and ledger calls happen here,
 * between commands, so {@link #recover} can continue a credit after a crash.
 *
 * <ul>
 *   <li>The same {@code (provider, providerRef)} is received once.</li>
 *   <li>A POS payment is in escrow before the merchant is asked. Accept settles it; reject
 *       and timeout return it through {@link ReturnFlow}. The three race on the version the decider saw.</li>
 *   <li>Money that screening stops stays in escrow until staff decide.</li>
 *   <li>So does money for an unknown account, unless the account is found first.</li>
 * </ul>
 */
public final class IncomingCreditFlow implements InternalCreditPort {
    private final Commands commands;
    private final IncomingCreditRepository credits;
    private final VirtualAccountDirectoryPort accounts;
    private final ScreeningPort screening;
    private final CoreBankingPort ledger;
    private final OutboxDrainer drainer;
    private final ReturnFlow returns;
    private final Clock clock;
    private final Duration acceptanceWindow;
    private final Duration recoverAfter;
    private final Duration reviewWithin;

    private final ReceiveCredit receiveCredit;
    private final HoldUnmatched holdUnmatched;
    private final MatchAccount matchAccount;
    private final SendToReview sendToReview;
    private final BlockCredit blockCredit;
    private final ReleaseHeldCredit releaseHeldCredit;
    private final AwaitAcceptance awaitAcceptance;
    private final CreditBeneficiary creditBeneficiary;
    private final AcceptCredit acceptCredit;
    private final RecordInternalCredit recordInternalCredit;

    /** @param recoverAfter how long a credit must be idle before {@link #recover} touches it */
    public IncomingCreditFlow(
            Commands commands,
            IncomingCreditRepository credits,
            InternalCreditRepository internalCredits,
            VirtualAccountDirectoryPort accounts,
            ScreeningPort screening,
            CoreBankingPort ledger,
            OutboxDrainer drainer,
            ReturnFlow returns,
            Clock clock,
            Duration acceptanceWindow,
            Duration recoverAfter,
            Duration reviewWithin
    ) {
        this.commands = commands;
        this.credits = credits;
        this.accounts = accounts;
        this.screening = screening;
        this.ledger = ledger;
        this.drainer = drainer;
        this.returns = returns;
        this.clock = clock;
        this.acceptanceWindow = acceptanceWindow;
        this.recoverAfter = recoverAfter;
        this.reviewWithin = reviewWithin;
        this.receiveCredit = new ReceiveCredit(credits, clock);
        this.holdUnmatched = new HoldUnmatched(credits, clock);
        this.matchAccount = new MatchAccount(credits, clock);
        this.sendToReview = new SendToReview(credits, clock);
        this.blockCredit = new BlockCredit(credits, clock);
        this.releaseHeldCredit = new ReleaseHeldCredit(credits, clock);
        this.awaitAcceptance = new AwaitAcceptance(credits, clock);
        this.creditBeneficiary = new CreditBeneficiary(credits, clock);
        this.acceptCredit = new AcceptCredit(credits, clock);
        this.recordInternalCredit = new RecordInternalCredit(internalCredits);
    }

    public IncomingCredit receive(ReceiveCommand notification, Caller caller) {
        if (notification.amount().amountMinor() <= 0) {
            throw new RefusedRequestException("amount must be positive");
        }
        if (notification.payer().market() != notification.market()
                || notification.amount().currency() != notification.market().currency()) {
            throw new RefusedRequestException("inbound payment does not match its market");
        }
        var account = accounts.resolve(notification.market(), notification.destinationAccountRef()).orElse(null);
        var received = run(receiveCredit, new ReceiveCredit.Params(notification, account), caller);
        return received.created() && received.credit().state() == IncomingCreditState.SCREENING
                ? screen(received.credit(), caller)
                : received.credit();
    }

    public DecisionResult accept(UUID creditId, long expectedVersion, String actor, Caller caller) {
        return run(acceptCredit, new AcceptCredit.Params(creditId, expectedVersion, actor), caller);
    }

    /** Staff overrule screening. Only a credit that screening stopped can be released. */
    public DecisionResult release(UUID creditId, long expectedVersion, String actor, String reason, Caller caller) {
        return run(releaseHeldCredit, new ReleaseHeldCredit.Params(
                creditId, expectedVersion, actor, reason, clock.instant().plus(acceptanceWindow)), caller);
    }

    /** Continues a credit whose worker died between two steps. */
    public IncomingCredit recover(UUID creditId, Caller caller) {
        var credit = credits.get(creditId);
        if (busy(credit)) {
            return credit;
        }
        return switch (credit.state()) {
            case RECEIVED -> match(credit, caller);
            case SCREENING -> screenOrReview(credit, caller);
            case RETURN_PENDING -> returns.recover(credit, caller);
            case IN_REVIEW, BLOCKED, AWAITING_ACCEPTANCE, CREDITED, RETURNED -> credit;
        };
    }

    /** An account still not found leaves the credit as it is. Nobody is credited on a guess. */
    private IncomingCredit match(IncomingCredit credit, Caller caller) {
        var account = accounts.resolve(credit.market(), credit.destinationAccountRef());
        if (account.isEmpty()) {
            return credit.unmatched() ? credit : run(holdUnmatched, credit.id(), caller);
        }
        var matched = run(matchAccount, new MatchAccount.Params(credit.id(), account.get()), caller);
        return matched.state() == IncomingCreditState.SCREENING ? screen(matched, caller) : matched;
    }

    /** Changed so recently that a worker may still be between two steps. */
    private boolean busy(IncomingCredit credit) {
        return credit.updatedAt().plus(recoverAfter).isAfter(clock.instant());
    }

    @Override
    public void payoutChanged(OutboxIntent.ReturnPayoutChanged change, Caller caller) {
        returns.payoutChanged(change, caller);
    }

    /** Called by the relay, which delivers whatever this writes in its next pass. */
    @Override
    public void record(InternalCreditNotice notice, Caller caller) {
        commands.run(recordInternalCredit, notice, caller);
    }

    /** The bank has this money, so after a day without screening a person decides. Until then the alert says it is stuck. */
    private IncomingCredit screenOrReview(IncomingCredit credit, Caller caller) {
        try {
            return screen(credit, caller);
        } catch (RuntimeException failure) {
            if (credit.updatedAt().plus(reviewWithin).isAfter(clock.instant())) {
                throw failure;
            }
            return run(sendToReview, credit.id(), caller);
        }
    }

    private IncomingCredit screen(IncomingCredit credit, Caller caller) {
        return switch (screening.screenInbound(credit.id(), credit.amount(), credit.market())) {
            case BLOCK -> run(blockCredit, credit.id(), caller);
            case CHALLENGE -> run(sendToReview, credit.id(), caller);
            case ALLOW, WARN -> allow(credit, caller);
        };
    }

    private IncomingCredit allow(IncomingCredit credit, Caller caller) {
        if (credit.policy().acceptance() == AcceptanceRequirement.NONE) {
            return run(creditBeneficiary, credit.id(), caller);
        }
        // Suspense first. Crediting the spendable balance here would let the merchant
        // spend funds they are still allowed to reject.
        ledger.escrow(LedgerKeys.escrow(credit.id()), credit.id(), credit.amount());
        return run(awaitAcceptance, new AwaitAcceptance.Params(credit.id(), clock.instant().plus(acceptanceWindow)), caller);
    }

    private <P, R> R run(Command<P, R> command, P params, Caller caller) {
        var result = commands.run(command, params, caller);
        drainer.drain();
        return result;
    }
}
