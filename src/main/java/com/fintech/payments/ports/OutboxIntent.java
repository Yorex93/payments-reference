package com.fintech.payments.ports;

import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * What the outbox owes the outside world. Domain code appends one of these instead of
 * calling the ledger, so a posting cannot happen unless the transition behind it was
 * saved. Holds and funding a return are missing on purpose: a flow needs their answer
 * before it continues, so it calls the ledger itself between commands. Domain
 * events are missing too; they go to the {@link EventLog}. Ledger intents carry their
 * idempotency key.
 */
public sealed interface OutboxIntent {
    /** How the streams of money begin. Everything else can be late without a wrong balance. */
    String MONEY = "money:";

    /**
     * What must stay in order. Money and read models of one payment are different streams,
     * so a slow read model never delays a posting. Read models check versions themselves.
     */
    default String stream() {
        return switch (this) {
            case CaptureHold capture -> MONEY + capture.transferId();
            case ReleaseHold release -> MONEY + release.transferId();
            case PostCredit credit -> MONEY + credit.creditId();
            case Escrow escrow -> MONEY + escrow.creditId();
            case Settle settle -> MONEY + settle.creditId();
            // The credit of a return may send this money on, so it has to be there first.
            case Refund refund -> MONEY + (LedgerAccounts.isReturn(refund.account())
                    ? LedgerAccounts.creditOf(refund.account()) : refund.transferId());
            case ReturnPayoutChanged changed -> MONEY + LedgerAccounts.creditOf(changed.returnAccount());
            case ReverseWriteOff loss -> MONEY + loss.transferId();
            case WriteOff loss -> MONEY + loss.transferId();
            case SendReturn sent -> MONEY + sent.creditId();
            case ReverseSendReturn back -> MONEY + back.creditId();
            case RecordInternalCredit record -> MONEY + record.notice().sourceTransferId();
            case Project project -> "view:" + project.activity().id();
            case ProjectCustomer customer -> "view:" + customer.snapshot().paymentId();
            case AcceptanceRequested requested -> "terminal:" + requested.creditId();
        };
    }

    /** What the ledger has to book for this, or null if it is not a posting. */
    default LedgerPosting posting() {
        return switch (this) {
            case CaptureHold(var transfer, var amount, var beneficiary, var key) -> LedgerPosting.captureHold(key, transfer, amount, beneficiary);
            case ReleaseHold(var transfer, var amount, var source, var key) -> LedgerPosting.releaseHold(key, transfer, amount, source);
            case PostCredit(_, var amount, var account, var key) -> LedgerPosting.postInboundCredit(key, amount, account);
            case Escrow(var credit, var amount, var key) -> LedgerPosting.escrow(key, credit, amount);
            case Settle(var credit, var amount, var merchant, var key) -> LedgerPosting.settle(key, credit, amount, merchant);
            case Refund(_, var amount, var account, var key) -> LedgerPosting.refund(key, amount, account);
            case ReverseWriteOff(var transfer, var amount, var key) -> LedgerPosting.reverseWriteOff(key, transfer, amount);
            case WriteOff(var transfer, var amount, var key) -> LedgerPosting.writeOff(key, transfer, amount);
            case SendReturn(var credit, var amount, var key) -> LedgerPosting.sendReturn(key, credit, amount);
            case ReverseSendReturn(var credit, var amount, var key) -> LedgerPosting.reverseSendReturn(key, credit, amount);
            case ReturnPayoutChanged _, RecordInternalCredit _, Project _, ProjectCustomer _, AcceptanceRequested _ -> null;
        };
    }

    /** {@code beneficiaryAccount} is set only for a book transfer. */
    record CaptureHold(UUID transferId, Money amount, String beneficiaryAccount, String key) implements OutboxIntent {
    }

    record ReleaseHold(UUID transferId, Money amount, String sourceAccount, String key) implements OutboxIntent {
    }

    record PostCredit(UUID creditId, Money amount, String accountRef, String key) implements OutboxIntent {
    }

    /** Sets aside money that screening stopped. A POS payment is escrowed by its flow, before the merchant is asked. */
    record Escrow(UUID creditId, Money amount, String key) implements OutboxIntent {
    }

    record Settle(UUID creditId, Money amount, String merchantAccount, String key) implements OutboxIntent {
    }

    record Refund(UUID transferId, Money amount, String account, String key) implements OutboxIntent {
    }

    /**
     * Staff found out something about a payout that was thought to be finished. The credit decides what it means.
     *
     * @param refunded the payout itself has put the money back into the return account
     */
    record ReturnPayoutChanged(
            UUID transferId, UUID attemptId, Money amount, String returnAccount, boolean paid, boolean refunded
    ) implements OutboxIntent {
    }

    /** The payment booked as a loss turned out to be the only one, and the customer has been charged for it. */
    record ReverseWriteOff(UUID transferId, Money amount, String key) implements OutboxIntent {
    }

    record WriteOff(UUID transferId, Money amount, String key) implements OutboxIntent {
    }

    record SendReturn(UUID creditId, Money amount, String key) implements OutboxIntent {
    }

    record ReverseSendReturn(UUID creditId, Money amount, String key) implements OutboxIntent {
    }

    /** Tells inbound that a book transfer completed. */
    record RecordInternalCredit(InternalCreditNotice notice) implements OutboxIntent {
    }

    record Project(PaymentActivity activity) implements OutboxIntent {
    }

    record ProjectCustomer(CustomerPaymentSnapshot snapshot) implements OutboxIntent {
    }

    record AcceptanceRequested(UUID creditId, String terminalRef, Money amount, Instant deadline) implements OutboxIntent {
    }
}
