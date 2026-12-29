package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerAccount;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Ledger double that still enforces the money rules a real core-banking post would.
 * Each idempotency key is stored once. Capture refuses a hold that was already released,
 * and release refuses a hold that was already captured. Settle refuses escrow that was
 * already returned, and a return refuses escrow that was already settled. That pairing
 * is what keeps a racy POS accept and timeout from both moving the same suspense balance
 * if both outbox rows were ever drained. The accounts of returns and losses
 * have real balances, as in the real ledger, so money for one return cannot leave twice.
 */
public final class InMemoryCoreBanking implements CoreBankingPort {
    private final Map<String, PostingReceipt> receipts = new LinkedHashMap<>();
    private final List<String> invocations = new ArrayList<>();
    private final Map<String, String> refusals = new HashMap<>();
    private final Map<String, Long> balances = new HashMap<>();

    /** Customer accounts have no balance here, so a test says which one is short. */
    public synchronized void refuseDebits(String account, String reason) {
        refusals.put(account, reason);
    }

    public synchronized void allowDebits(String account) {
        refusals.remove(account);
    }

    @Override
    public synchronized PostingReceipt reserveHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        requireFunds(idempotencyKey, sourceAccount);
        var ours = LedgerAccounts.isReturn(sourceAccount) || LedgerAccounts.isLoss(sourceAccount);
        if (!receipts.containsKey(idempotencyKey) && ours && balance(sourceAccount) < amount.amountMinor()) {
            throw new FundsRefusedException("INSUFFICIENT_FUNDS");
        }
        return once(idempotencyKey, amount, () -> {
            move(sourceAccount, -amount.amountMinor());
            return receipt(LedgerPosting.reserveHold(idempotencyKey, transferId, amount, sourceAccount));
        });
    }

    @Override
    public synchronized PostingReceipt captureHold(String idempotencyKey, UUID transferId, Money amount, String beneficiaryAccount) {
        invocations.add(idempotencyKey);
        var existing = receipts.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        var hold = receipts.get(LedgerKeys.hold(transferId));
        if (hold == null) {
            throw new IllegalStateException("no hold to capture for " + transferId);
        }
        if (receipts.containsKey(LedgerKeys.release(transferId))) {
            // release:{id} already won. Capturing now would spend funds we gave back.
            throw new IllegalStateException("hold already released for " + transferId);
        }
        var receipt = receipt(LedgerPosting.captureHold(idempotencyKey, transferId, hold.amount(), beneficiaryAccount));
        receipts.put(idempotencyKey, receipt);
        return receipt;
    }

    @Override
    public synchronized PostingReceipt releaseHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        invocations.add(idempotencyKey);
        var existing = receipts.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        var hold = receipts.get(LedgerKeys.hold(transferId));
        if (hold == null) {
            throw new IllegalStateException("no hold to release for " + transferId);
        }
        if (receipts.containsKey(LedgerKeys.post(transferId))) {
            // post:{id} already won. Releasing now would refund a completed payment.
            throw new IllegalStateException("hold already captured for " + transferId);
        }
        var receipt = receipt(LedgerPosting.releaseHold(idempotencyKey, transferId, hold.amount(), sourceAccount));
        move(sourceAccount, amount.amountMinor());
        receipts.put(idempotencyKey, receipt);
        return receipt;
    }

    @Override
    public synchronized PostingReceipt postInboundCredit(String idempotencyKey, UUID creditId, Money amount, String accountRef) {
        return once(idempotencyKey, amount, () -> receipt(LedgerPosting.postInboundCredit(idempotencyKey, amount, accountRef)));
    }

    @Override
    public synchronized PostingReceipt escrow(String idempotencyKey, UUID creditId, Money amount) {
        return once(idempotencyKey, amount, () -> receipt(LedgerPosting.escrow(idempotencyKey, creditId, amount)));
    }

    @Override
    public synchronized PostingReceipt settle(String idempotencyKey, UUID creditId, Money amount, String merchantAccount) {
        invocations.add(idempotencyKey);
        var existing = receipts.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        var escrow = receipts.get(LedgerKeys.escrow(creditId));
        if (escrow == null) {
            throw new IllegalStateException("no escrow to settle for " + creditId);
        }
        if (receipts.containsKey(LedgerKeys.fundReturn(creditId))) {
            // return:{id} already took the suspense funds. Do not also settle them.
            throw new IllegalStateException("escrow already returned for " + creditId);
        }
        var receipt = receipt(LedgerPosting.settle(idempotencyKey, creditId, escrow.amount(), merchantAccount));
        receipts.put(idempotencyKey, receipt);
        return receipt;
    }

    @Override
    public synchronized PostingReceipt fundReturn(String idempotencyKey, UUID creditId, Money amount, String creditedAccount) {
        requireFunds(idempotencyKey, creditedAccount);
        invocations.add(idempotencyKey);
        var existing = receipts.get(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        if (creditedAccount == null && receipts.containsKey(LedgerKeys.settle(creditId))) {
            // settle:{id} already paid the merchant, so escrow is empty.
            throw new IllegalStateException("escrow already settled for " + creditId);
        }
        var receipt = receipt(LedgerPosting.fundReturn(idempotencyKey, creditId, amount, creditedAccount));
        move(LedgerAccounts.returnOf(creditId), amount.amountMinor());
        receipts.put(idempotencyKey, receipt);
        return receipt;
    }

    @Override
    public synchronized PostingReceipt refund(String idempotencyKey, UUID transferId, Money amount, String account) {
        return once(idempotencyKey, amount, () -> {
            move(account, amount.amountMinor());
            return receipt(LedgerPosting.refund(idempotencyKey, amount, account));
        });
    }

    @Override
    public synchronized PostingReceipt reverseWriteOff(String idempotencyKey, UUID transferId, Money amount) {
        return once(idempotencyKey, amount, () -> {
            move(LedgerAccounts.lossOn(transferId), amount.amountMinor());
            return receipt(LedgerPosting.reverseWriteOff(idempotencyKey, transferId, amount));
        });
    }

    @Override
    public synchronized PostingReceipt writeOff(String idempotencyKey, UUID transferId, Money amount) {
        return once(idempotencyKey, amount, () -> {
            move(LedgerAccounts.lossOn(transferId), -amount.amountMinor());
            return receipt(LedgerPosting.writeOff(idempotencyKey, transferId, amount));
        });
    }

    @Override
    public synchronized PostingReceipt sendReturn(String idempotencyKey, UUID creditId, Money amount) {
        var account = LedgerAccounts.returnOf(creditId);
        if (!receipts.containsKey(idempotencyKey) && balance(account) < amount.amountMinor()) {
            throw new IllegalStateException("the money of the return is not there for " + creditId);
        }
        return once(idempotencyKey, amount, () -> {
            move(account, -amount.amountMinor());
            return receipt(LedgerPosting.sendReturn(idempotencyKey, creditId, amount));
        });
    }

    @Override
    public synchronized PostingReceipt reverseSendReturn(String idempotencyKey, UUID creditId, Money amount) {
        var account = LedgerAccounts.returnOf(creditId);
        return once(idempotencyKey, amount, () -> {
            move(account, amount.amountMinor());
            return receipt(LedgerPosting.reverseSendReturn(idempotencyKey, creditId, amount));
        });
    }

    @Override
    public long balance(String accountRef, Currency currency) {
        return balance(accountRef);
    }

    @Override
    public synchronized Optional<PostingReceipt> find(String idempotencyKey) {
        return Optional.ofNullable(receipts.get(idempotencyKey));
    }

    @Override
    public Map<String, Object> request(LedgerPosting posting) {
        return Map.of("reference", posting.key(), "amount", posting.amount().amountMinor(), "currency", posting.amount().currency().name(),
                "source", nameOf(posting.source(), posting.amount().currency()), "destination", nameOf(posting.destination(), posting.amount().currency()));
    }

    @Override
    public String nameOf(LedgerAccount account, Currency currency) {
        return switch (account) {
            case LedgerAccount.Outside _ -> "outside";
            case LedgerAccount.Hold(var transferId) -> "hold:" + transferId;
            case LedgerAccount.Escrow _ -> "demo-escrow";
            case LedgerAccount.Named(var accountRef) -> accountRef;
        };
    }

    private PostingReceipt receipt(LedgerPosting posting) {
        var currency = posting.amount().currency();
        var destination = nameOf(posting.destination(), currency);
        return new PostingReceipt(posting.key(), posting.operation(), posting.amount(), "demo-ledger-" + posting.key(),
                posting.accountRef() == null ? destination : posting.accountRef(), nameOf(posting.source(), currency), destination);
    }

    public synchronized boolean applied(String idempotencyKey) {
        return receipts.containsKey(idempotencyKey);
    }

    public synchronized int invocationCount(String idempotencyKey) {
        return (int) invocations.stream().filter(idempotencyKey::equals).count();
    }

    public synchronized List<PostingReceipt> receipts() {
        return List.copyOf(receipts.values());
    }

    /** Kept for returns and losses only. */
    public synchronized long balance(String account) {
        return balances.getOrDefault(account, 0L);
    }

    private void move(String account, long amountMinor) {
        if (LedgerAccounts.isReturn(account) || LedgerAccounts.isLoss(account)) {
            balances.merge(account, amountMinor, Long::sum);
        }
    }

    private void requireFunds(String key, String account) {
        if (!receipts.containsKey(key) && refusals.containsKey(account)) {
            throw new FundsRefusedException(refusals.get(account));
        }
    }

    /** Same key, same receipt. This is the idempotent retry of a redelivered outbox row. */
    private PostingReceipt once(String key, Money amount, Supplier<PostingReceipt> factory) {
        invocations.add(key);
        var existing = receipts.get(key);
        if (existing != null) {
            if (!existing.amount().equals(amount)) {
                throw new IllegalStateException(key + " was already used for a different posting");
            }
            return existing;
        }
        var created = factory.get();
        receipts.put(key, created);
        return created;
    }
}
