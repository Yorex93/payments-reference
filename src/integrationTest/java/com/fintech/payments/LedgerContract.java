package com.fintech.payments;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the flows rely on from any ledger. The demo double and Formance must both pass it. */
abstract class LedgerContract {
    static final Money AMOUNT = new Money(5_000, Market.NG.currency());
    final UUID id = UUID.randomUUID();
    final String account = "customer/" + UUID.randomUUID();

    abstract CoreBankingPort ledger();

    /** Makes sure {@code account} can pay {@link #AMOUNT} exactly once. */
    abstract void fund(String account);

    /** Makes sure {@code account} cannot pay anything. */
    abstract void empty(String account);

    /** Only a write-off may take the account of a loss below zero. */
    @Test
    void aLossIsNoMoneyToPayWith() {
        var loss = LedgerAccounts.lossOn(id);
        ledger().writeOff(LedgerKeys.writeOff(id, 1), id, AMOUNT);

        assertThrows(FundsRefusedException.class, () -> ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, loss));

        assertEquals(-AMOUNT.amountMinor(), ledger().balance(loss, AMOUNT.currency()));
    }

    @Test
    void aRepeatedKeyReturnsTheFirstPosting() {
        fund(account);
        var first = ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        var again = ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);

        assertEquals(first, again);
        assertEquals(first, ledger().find(LedgerKeys.hold(id)).orElseThrow());
    }

    @Test
    void anEmptyAccountIsRefusedAndCanTryAgainOnceItHasMoney() {
        empty(account);
        assertThrows(FundsRefusedException.class, () -> ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, account));
        assertTrue(ledger().find(LedgerKeys.hold(id)).isEmpty());

        fund(account);
        ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        assertTrue(ledger().find(LedgerKeys.hold(id)).isPresent());
    }

    /** A bug would otherwise look like a repeat, and the second amount would never move. */
    @Test
    void aKeyUsedForAnotherAmountIsRefused() {
        ledger().writeOff(LedgerKeys.writeOff(id, 1), id, AMOUNT);

        assertThrows(IllegalStateException.class, () -> ledger().writeOff(LedgerKeys.writeOff(id, 1), id, new Money(1, AMOUNT.currency())));

        assertEquals(-AMOUNT.amountMinor(), ledger().balance(LedgerAccounts.lossOn(id), AMOUNT.currency()));
    }

    @Test
    void aHoldIsCapturedOrReleasedNeverBoth() {
        fund(account);
        ledger().reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        ledger().captureHold(LedgerKeys.post(id), id, AMOUNT, null);

        var refused = assertThrows(RuntimeException.class,
                () -> ledger().releaseHold(LedgerKeys.release(id), id, AMOUNT, account));
        assertFalse(refused instanceof FundsRefusedException, "a double spend is a bug, not a poor customer");
        assertTrue(ledger().find(LedgerKeys.release(id)).isEmpty());
    }

    @Test
    void escrowIsSettledOrReturnedNeverBoth() {
        ledger().escrow(LedgerKeys.escrow(id), id, AMOUNT);
        ledger().fundReturn(LedgerKeys.fundReturn(id), id, AMOUNT, null);

        assertThrows(IllegalStateException.class, () -> ledger().settle(LedgerKeys.settle(id), id, AMOUNT, account));
        ledger().sendReturn(LedgerKeys.sendReturn(id, 1), id, AMOUNT);
    }

    @Test
    void nothingIsCapturedWithoutAHold() {
        assertThrows(IllegalStateException.class, () -> ledger().captureHold(LedgerKeys.post(id), id, AMOUNT, null));
    }
}
