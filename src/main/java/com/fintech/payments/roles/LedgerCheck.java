package com.fintech.payments.roles;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.app.TransferFlow;
import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.ports.UnusablePostingException;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.InParallel;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.TransferProfile;
import com.fintech.payments.shared.UnreadableRowsException;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares finished payments with what the ledger has. Every posting is delivered until it
 * succeeds, so a difference means a bug, or somebody who changed one side by hand.
 */
public final class LedgerCheck {
    private static final System.Logger LOG = System.getLogger(LedgerCheck.class.getName());
    private static final int LONGEST = 256;
    /** More payments than this that cannot be read are an outage, and not a list for people. */
    public static final int UNREAD_IN_AN_OUTAGE = 1_000;

    private final TransferRepository transfers;
    private final IncomingCreditRepository credits;
    private final InternalCreditRepository internalCredits;
    private final TransferFlow outbound;
    private final CoreBankingPort ledger;
    private final LedgerDifferences differences;
    private final int atOnce;

    public LedgerCheck(
            TransferRepository transfers, IncomingCreditRepository credits, InternalCreditRepository internalCredits, TransferFlow outbound,
            CoreBankingPort ledger, LedgerDifferences differences, int atOnce
    ) {
        this.transfers = transfers;
        this.credits = credits;
        this.internalCredits = internalCredits;
        this.outbound = outbound;
        this.ledger = ledger;
        this.differences = differences;
        this.atOnce = atOnce;
    }

    /**
     * Looks at the payments that last changed in this time, and again at those already known to differ.
     * A payment that cannot be read is listed too, so one of them does not keep the others from being compared.
     *
     * @param keepLease called before each payment
     */
    public void compare(Instant from, Instant until, Runnable keepLease) {
        var known = differences.open(Integer.MAX_VALUE);
        var listed = known.stream().map(LedgerDifferences.Difference::paymentId).collect(Collectors.toSet());
        var unread = new ConcurrentHashMap<UUID, LedgerDifferences.Kind>();
        UnreadableRowsException.afterAll(() -> {
            try (var work = new InParallel(atOnce)) {
                for (var difference : known) {
                    keepLease.run();
                    work.run(difference.paymentId(), () -> note(difference.paymentId(), difference.kind(), switch (difference.kind()) {
                        case TRANSFER -> difference(transfers.get(difference.paymentId()));
                        case CREDIT -> difference(credits.get(difference.paymentId()));
                    }));
                }
                UnreadableRowsException.afterAll(() -> transfers.eachUpdatedSince(from, transfer -> {
                    keepLease.run();
                    if (!transfer.updatedAt().isAfter(until) && !listed.contains(transfer.id())) {
                        work.run(transfer.id(), () -> look(transfer.id(), LedgerDifferences.Kind.TRANSFER, () -> difference(transfer), unread));
                    }
                }), () -> credits.eachUpdatedSince(from, credit -> {
                    keepLease.run();
                    if (!credit.updatedAt().isAfter(until) && !listed.contains(credit.id())) {
                        work.run(credit.id(), () -> look(credit.id(), LedgerDifferences.Kind.CREDIT, () -> difference(credit), unread));
                    }
                }));
            }
        }, () -> listUnread(unread));
    }

    private void listUnread(Map<UUID, LedgerDifferences.Kind> unread) {
        if (unread.size() > UNREAD_IN_AN_OUTAGE) {
            throw new IllegalStateException(unread.size() + " payments could not be compared with the ledger");
        }
        unread.forEach((id, kind) -> list(id, kind, "it could not be compared with the ledger"));
    }

    private void look(UUID id, LedgerDifferences.Kind kind, Supplier<String> difference, Map<UUID, LedgerDifferences.Kind> unread) {
        try {
            note(id, kind, difference.get());
        } catch (RuntimeException failure) {
            unread.put(id, kind);
            throw failure;
        }
    }

    private void note(UUID id, LedgerDifferences.Kind kind, String wrong) {
        if (wrong == null) {
            differences.gone(id);
            return;
        }
        var difference = fitting(wrong);
        LOG.log(System.Logger.Level.ERROR, () -> kind + " " + id + ": " + difference);
        list(id, kind, difference);
    }

    /** An explained payment is opened again: it is here because it changed, and nobody has explained that. */
    private void list(UUID id, LedgerDifferences.Kind kind, String what) {
        if (!differences.reopen(id, what)) {
            differences.found(id, kind, what);
        }
    }

    /** Every thing that is wrong and not only the first, because staff explain what they read here. Null if nothing is. */
    private static String all(String... wrong) {
        var found = Stream.of(wrong).filter(Objects::nonNull).collect(Collectors.joining("; "));
        return found.isEmpty() ? null : found;
    }

    /** Cut to what the store takes, with a hash of the whole text so that a change behind the cut is seen. */
    public static String fitting(String what) {
        if (what.length() <= LONGEST) {
            return what;
        }
        var hash = " ... #%08x".formatted(what.hashCode());
        return what.substring(0, LONGEST - hash.length()) + hash;
    }

    /** What is wrong, or null. */
    private String difference(Transfer transfer) {
        var id = transfer.id();
        var amount = transfer.amount();
        var wrong = switch (transfer.state()) {
            case COMPLETED -> lacks(captured(transfer));
            case FUNDS_RELEASED -> has(LedgerKeys.refund(id))
                    ? all(differs(captured(transfer)), lacks(LedgerPosting.refund(LedgerKeys.refund(id), amount, transfer.sourceAccountId())))
                    : lacks(released(transfer));
            case REJECTED -> {
                var held = has(LedgerKeys.hold(id)) && !has(LedgerKeys.release(id));
                if (held) {
                    // A worker died between placing this hold and learning that the transfer was rejected.
                    outbound.releaseUnusedHold(id, Commands.caller(new Principal.SystemJob("ledger-check")));
                }
                yield held ? "a rejected transfer still holds money" : differs(released(transfer));
            }
            case RECEIVED, VALIDATED, FUNDS_RESERVED, SUBMITTED, PENDING, FAILED, UNKNOWN -> null;
        };
        return all(wrong, lossesDiffer(transfer));
    }

    private LedgerPosting captured(Transfer transfer) {
        return LedgerPosting.captureHold(LedgerKeys.post(transfer.id()), transfer.id(), transfer.amount(), recipient(transfer));
    }

    private static LedgerPosting released(Transfer transfer) {
        return LedgerPosting.releaseHold(LedgerKeys.release(transfer.id()), transfer.id(), transfer.amount(), transfer.sourceAccountId());
    }

    /** Who got a book transfer, or null if the money left. Until the credit is recorded, only the posting says who. */
    private String recipient(Transfer transfer) {
        return transfer.profile() != TransferProfile.INTERNAL ? null
                : internalCredits.findBySourceTransfer(transfer.id()).map(InternalCredit::destinationAccountRef)
                        .or(() -> posted(LedgerKeys.post(transfer.id())).map(PostingReceipt::accountRef))
                        .orElse(null);
    }

    /** One payment is what the customer was charged for. Every other one a provider made has to be a loss. */
    private String lossesDiffer(Transfer transfer) {
        return transfer.profile() != TransferProfile.RETURN && transfer.profile() != TransferProfile.INTERNAL && transfer.settled()
                ? lossesDiffer(transfer, transfer.losses())
                : null; // a book transfer has no provider, and the credit of a return knows which payout counts
    }

    private String lossesDiffer(Transfer transfer, int losses) {
        var booked = -ledger.balance(LedgerAccounts.lossOn(transfer.id()), transfer.amount().currency());
        var expected = losses * transfer.amount().amountMinor();
        return booked == expected ? null : "losses of " + expected + " are due for transfer " + transfer.id() + ", but " + booked + " is booked";
    }

    private String difference(IncomingCredit credit) {
        var id = credit.id();
        var amount = credit.amount();
        var escrowed = credit.escrowRef() == null ? null : lacks(LedgerPosting.escrow(LedgerKeys.escrow(id), id, amount));
        return all(escrowed, switch (credit.state()) {
            case CREDITED -> {
                var credited = lacks(credited(credit));
                yield credit.creditReturn() == null ? credited : all(credited, leftInReturnAccount(credit));
            }
            case RETURNED -> all(credit.creditedAccount() == null ? null : differs(credited(credit)),
                    lacks(LedgerPosting.fundReturn(LedgerKeys.fundReturn(id), id, amount, credit.creditedAccount())), returnDiffers(credit));
            case RECEIVED, SCREENING, IN_REVIEW, BLOCKED, AWAITING_ACCEPTANCE, RETURN_PENDING -> null;
        });
    }

    private static LedgerPosting credited(IncomingCredit credit) {
        return credit.escrowRef() == null
                ? LedgerPosting.postInboundCredit(LedgerKeys.credit(credit.id()), credit.amount(), credit.creditedAccount())
                : LedgerPosting.settle(LedgerKeys.settle(credit.id()), credit.id(), credit.amount(), credit.creditedAccount());
    }

    /** The money has left the return account once, and every payout paid beside the one that counts is a loss. */
    private String returnDiffers(IncomingCredit credit) {
        var creditReturn = credit.creditReturn();
        var besides = creditReturn.payouts().paidBesides(creditReturn.returnTransferId());
        var losses = creditReturn.payouts().all().stream().map(payout -> transfers.get(payout.transferId()))
                .map(payout -> lossesDiffer(payout, payout.losses() + (besides.contains(payout.id()) ? 1 : 0)))
                .toArray(String[]::new);
        return all(leftInReturnAccount(credit), all(losses));
    }

    private String leftInReturnAccount(IncomingCredit credit) {
        var left = ledger.balance(LedgerAccounts.returnOf(credit.id()), credit.amount().currency());
        return left == 0 ? null : left + " is left in the account of the return";
    }

    /** Every part is compared. The right key and amount from the wrong account would charge somebody twice. */
    private String lacks(LedgerPosting expected) {
        try {
            var posted = ledger.find(expected.key());
            return posted.isEmpty() ? "the ledger lacks " + expected.key() : differs(posted.get(), expected);
        } catch (UnusablePostingException byHand) {
            return byHand.getMessage();
        }
    }

    /** The same for a posting that is not needed in every case, so it may be missing. */
    private String differs(LedgerPosting expected) {
        return has(expected.key()) ? lacks(expected) : null;
    }

    private String differs(PostingReceipt posted, LedgerPosting expected) {
        var currency = expected.amount().currency();
        if (!posted.amount().equals(expected.amount())) {
            return "the ledger has another amount for " + expected.key();
        }
        return posted.source().equals(ledger.nameOf(expected.source(), currency))
                && posted.destination().equals(ledger.nameOf(expected.destination(), currency))
                ? null : "the ledger has another account for " + expected.key();
    }

    /** Also if somebody made or undid it by hand. */
    private boolean has(String key) {
        try {
            return ledger.find(key).isPresent();
        } catch (UnusablePostingException byHand) {
            return true;
        }
    }

    private Optional<PostingReceipt> posted(String key) {
        try {
            return ledger.find(key);
        } catch (UnusablePostingException byHand) {
            return Optional.empty();
        }
    }
}
