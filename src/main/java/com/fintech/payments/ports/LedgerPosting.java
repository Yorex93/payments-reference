package com.fintech.payments.ports;

import com.fintech.payments.ports.LedgerAccount.Escrow;
import com.fintech.payments.ports.LedgerAccount.Hold;
import com.fintech.payments.ports.LedgerAccount.Named;
import com.fintech.payments.ports.LedgerAccount.Outside;
import com.fintech.payments.shared.Money;

import java.util.UUID;

/**
 * One movement of money, as it has to stand in the ledger. The ledger books it, staff read it
 * when they have to book it by hand, and the ledger check compares with it, so the three agree.
 *
 * @param accountRef kept with the posting, or null for the name of the destination
 */
public record LedgerPosting(String key, String operation, Money amount, LedgerAccount source, LedgerAccount destination, String accountRef) {
    private static final String WRITE_OFF = "WRITE_OFF";

    public static LedgerPosting reserveHold(String key, UUID transferId, Money amount, String sourceAccount) {
        return new LedgerPosting(key, "RESERVE_HOLD", amount, new Named(sourceAccount), new Hold(transferId), transferId.toString());
    }

    public static LedgerPosting captureHold(String key, UUID transferId, Money amount, String beneficiaryAccount) {
        return beneficiaryAccount == null
                ? new LedgerPosting(key, "CAPTURE_HOLD", amount, new Hold(transferId), new Outside(), transferId.toString())
                : new LedgerPosting(key, "CAPTURE_HOLD", amount, new Hold(transferId), new Named(beneficiaryAccount), beneficiaryAccount);
    }

    public static LedgerPosting releaseHold(String key, UUID transferId, Money amount, String sourceAccount) {
        return new LedgerPosting(key, "RELEASE_HOLD", amount, new Hold(transferId), new Named(sourceAccount), transferId.toString());
    }

    public static LedgerPosting postInboundCredit(String key, Money amount, String accountRef) {
        return new LedgerPosting(key, "POST_CREDIT", amount, new Outside(), new Named(accountRef), accountRef);
    }

    public static LedgerPosting escrow(String key, UUID creditId, Money amount) {
        return new LedgerPosting(key, "ESCROW", amount, new Outside(), new Escrow(creditId), null);
    }

    public static LedgerPosting settle(String key, UUID creditId, Money amount, String merchantAccount) {
        return new LedgerPosting(key, "SETTLE", amount, new Escrow(creditId), new Named(merchantAccount), merchantAccount);
    }

    public static LedgerPosting fundReturn(String key, UUID creditId, Money amount, String creditedAccount) {
        var source = creditedAccount == null ? new Escrow(creditId) : new Named(creditedAccount);
        return new LedgerPosting(key, "FUND_RETURN", amount, source, returnOf(creditId), LedgerAccounts.returnOf(creditId));
    }

    public static LedgerPosting sendReturn(String key, UUID creditId, Money amount) {
        return new LedgerPosting(key, "SEND_RETURN", amount, returnOf(creditId), new Outside(), LedgerAccounts.returnOf(creditId));
    }

    public static LedgerPosting reverseSendReturn(String key, UUID creditId, Money amount) {
        return new LedgerPosting(key, "SEND_RETURN_REVERSED", amount, new Outside(), returnOf(creditId), LedgerAccounts.returnOf(creditId));
    }

    public static LedgerPosting refund(String key, Money amount, String account) {
        return new LedgerPosting(key, "REFUND", amount, new Outside(), new Named(account), account);
    }

    public static LedgerPosting writeOff(String key, UUID transferId, Money amount) {
        return new LedgerPosting(key, WRITE_OFF, amount, new Named(LedgerAccounts.lossOn(transferId)), new Outside(), transferId.toString());
    }

    public static LedgerPosting reverseWriteOff(String key, UUID transferId, Money amount) {
        return new LedgerPosting(key, "WRITE_OFF_REVERSED", amount, new Outside(), new Named(LedgerAccounts.lossOn(transferId)), transferId.toString());
    }

    /** Money from outside, or a loss we book. A payment may not: the account of a loss is no money to pay with. */
    public boolean mayOverdraw() {
        return source instanceof Outside || operation.equals(WRITE_OFF);
    }

    private static Named returnOf(UUID creditId) {
        return new Named(LedgerAccounts.returnOf(creditId));
    }
}
