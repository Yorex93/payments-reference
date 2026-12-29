package com.fintech.payments.ports;

import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Ledger port. Payments contexts depend on this, not on a core-banking client, so the
 * demo double and a real ledger can share the same idempotency contract. Every method
 * takes the key from {@link LedgerKeys}, and a repeated key returns the first receipt.
 * Capture and release are mutually exclusive for a transfer; settle and a return funded
 * from escrow are mutually exclusive for a credit.
 *
 * <p>{@link #reserveHold} and {@link #fundReturn} take money from a customer, so they can
 * throw {@link FundsRefusedException}. The others move money already set aside.
 */
public interface CoreBankingPort {
    PostingReceipt reserveHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount);

    /** @param beneficiaryAccount the recipient of a book transfer, or null when the money leaves through a scheme */
    PostingReceipt captureHold(String idempotencyKey, UUID transferId, Money amount, String beneficiaryAccount);

    PostingReceipt releaseHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount);

    PostingReceipt postInboundCredit(String idempotencyKey, UUID creditId, Money amount, String accountRef);

    PostingReceipt escrow(String idempotencyKey, UUID creditId, Money amount);

    PostingReceipt settle(String idempotencyKey, UUID creditId, Money amount, String merchantAccount);

    /**
     * Moves the money of a return into {@link LedgerAccounts#returnOf}, before anything is paid out.
     *
     * @param creditedAccount who has the money now, or null while it is still in escrow
     */
    PostingReceipt fundReturn(String idempotencyKey, UUID creditId, Money amount, String creditedAccount);

    /** Records that a scheme took a funded return. */
    PostingReceipt sendReturn(String idempotencyKey, UUID creditId, Money amount);

    /** Takes back one {@link #sendReturn}: the payout did not arrive after all. */
    PostingReceipt reverseSendReturn(String idempotencyKey, UUID creditId, Money amount);

    /** The reverse of a capture through a scheme: the provider took the money back, or never sent it. */
    PostingReceipt refund(String idempotencyKey, UUID transferId, Money amount, String account);

    /**
     * Books money a scheme paid out after the hold behind it was given back or paid by another
     * provider. It is our loss until somebody recovers it, and the ledger agrees with the bank again.
     */
    PostingReceipt writeOff(String idempotencyKey, UUID transferId, Money amount);

    /** Takes back one {@link #writeOff}. */
    PostingReceipt reverseWriteOff(String idempotencyKey, UUID transferId, Money amount);

    /** In minor units, for the accounts in {@link LedgerAccounts}. */
    long balance(String accountRef, Currency currency);

    /** @throws UnusablePostingException if what the ledger has under this key cannot be a posting of ours */
    Optional<PostingReceipt> find(String idempotencyKey);

    /** What this ledger is asked to book for a posting, word for word. Whoever books it by hand sends the same. */
    Map<String, Object> request(LedgerPosting posting);

    /** What this ledger calls the account, as in {@link PostingReceipt#source}. */
    String nameOf(LedgerAccount account, Currency currency);
}
