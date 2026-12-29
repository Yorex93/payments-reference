package com.fintech.payments.runtime;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.LedgerAccount;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Refuses ledger postings from inside a command. Reads are allowed. */
public final class GuardedCoreBanking implements CoreBankingPort {
    private final CoreBankingPort delegate;
    private final OutsideCalls calls;

    public GuardedCoreBanking(CoreBankingPort delegate, OutsideCalls calls) {
        this.delegate = delegate;
        this.calls = calls;
    }

    private PostingReceipt post(String operation, Supplier<PostingReceipt> posting) {
        Commands.requireNoneRunning("the ledger");
        return calls.watch("ledger", operation, posting);
    }

    @Override
    public PostingReceipt reserveHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        return post("reserve_hold", () -> delegate.reserveHold(idempotencyKey, transferId, amount, sourceAccount));
    }

    @Override
    public PostingReceipt captureHold(String idempotencyKey, UUID transferId, Money amount, String beneficiaryAccount) {
        return post("capture_hold", () -> delegate.captureHold(idempotencyKey, transferId, amount, beneficiaryAccount));
    }

    @Override
    public PostingReceipt releaseHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        return post("release_hold", () -> delegate.releaseHold(idempotencyKey, transferId, amount, sourceAccount));
    }

    @Override
    public PostingReceipt postInboundCredit(String idempotencyKey, UUID creditId, Money amount, String accountRef) {
        return post("post_inbound_credit", () -> delegate.postInboundCredit(idempotencyKey, creditId, amount, accountRef));
    }

    @Override
    public PostingReceipt escrow(String idempotencyKey, UUID creditId, Money amount) {
        return post("escrow", () -> delegate.escrow(idempotencyKey, creditId, amount));
    }

    @Override
    public PostingReceipt settle(String idempotencyKey, UUID creditId, Money amount, String merchantAccount) {
        return post("settle", () -> delegate.settle(idempotencyKey, creditId, amount, merchantAccount));
    }

    @Override
    public PostingReceipt fundReturn(String idempotencyKey, UUID creditId, Money amount, String creditedAccount) {
        return post("fund_return", () -> delegate.fundReturn(idempotencyKey, creditId, amount, creditedAccount));
    }

    @Override
    public PostingReceipt refund(String idempotencyKey, UUID transferId, Money amount, String account) {
        return post("refund", () -> delegate.refund(idempotencyKey, transferId, amount, account));
    }

    @Override
    public PostingReceipt reverseWriteOff(String idempotencyKey, UUID transferId, Money amount) {
        return post("reverse_write_off", () -> delegate.reverseWriteOff(idempotencyKey, transferId, amount));
    }

    @Override
    public PostingReceipt writeOff(String idempotencyKey, UUID transferId, Money amount) {
        return post("write_off", () -> delegate.writeOff(idempotencyKey, transferId, amount));
    }

    @Override
    public PostingReceipt sendReturn(String idempotencyKey, UUID creditId, Money amount) {
        return post("send_return", () -> delegate.sendReturn(idempotencyKey, creditId, amount));
    }

    @Override
    public PostingReceipt reverseSendReturn(String idempotencyKey, UUID creditId, Money amount) {
        return post("reverse_send_return", () -> delegate.reverseSendReturn(idempotencyKey, creditId, amount));
    }

    @Override
    public long balance(String accountRef, Currency currency) {
        return calls.watch("ledger", "balance", () -> delegate.balance(accountRef, currency));
    }

    @Override
    public Optional<PostingReceipt> find(String idempotencyKey) {
        return calls.watch("ledger", "find", () -> delegate.find(idempotencyKey));
    }

    @Override
    public Map<String, Object> request(LedgerPosting posting) {
        return delegate.request(posting);
    }

    @Override
    public String nameOf(LedgerAccount account, Currency currency) {
        return delegate.nameOf(account, currency);
    }
}
