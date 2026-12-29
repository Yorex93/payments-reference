package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The contract against a real Formance Ledger, plus the balances only a real one keeps. */
@Testcontainers(disabledWithoutDocker = true)
class FormanceLedgerTest extends LedgerContract {
    private static FormanceCoreBanking ledger;

    @BeforeAll
    static void connect() {
        ledger = new FormanceCoreBanking(FormanceContainer.url(), "contract", Duration.ofSeconds(10));
        ledger.createLedger();
        ledger.createLedger();
    }

    @Override
    CoreBankingPort ledger() {
        return ledger;
    }

    @Override
    void fund(String account) {
        var creditId = UUID.randomUUID();
        ledger.postInboundCredit(LedgerKeys.credit(creditId), creditId, AMOUNT, account);
    }

    @Override
    void empty(String account) {
    }

    /** So a role can start while the ledger is away, and nobody has to create it by hand. */
    @Test
    void aLedgerThatDoesNotExistYetIsCreatedByItsFirstUse() {
        var late = new FormanceCoreBanking(FormanceContainer.url(), "created-late", Duration.ofSeconds(10));
        assertEquals(Optional.empty(), late.find(LedgerKeys.credit(id)));

        var unborn = new FormanceCoreBanking(FormanceContainer.url(), "created-later", Duration.ofSeconds(10));
        unborn.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account);
        assertEquals(5_000, unborn.balance(account, AMOUNT.currency()));
    }

    /** A provider can say paid, not paid, and paid again. */
    @Test
    void aReturnCanBeSentAndTakenBackMoreThanOnce() {
        ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account);
        ledger.fundReturn(LedgerKeys.fundReturn(id), id, AMOUNT, account);
        for (var version = 1; version < 6; version += 2) {
            ledger.sendReturn(LedgerKeys.sendReturn(id, version), id, AMOUNT);
            assertEquals(0, balance(LedgerAccounts.returnOf(id)));
            ledger.reverseSendReturn(LedgerKeys.reverseSendReturn(id, version + 1), id, AMOUNT);
            assertEquals(5_000, balance(LedgerAccounts.returnOf(id)));
        }
        ledger.writeOff(LedgerKeys.writeOff(id, 1), id, AMOUNT);
        assertEquals(-5_000, balance(LedgerAccounts.lossOn(id)));
    }

    @Test
    void aHoldLeavesTheCustomerAndAReleaseGivesItBack() {
        fund(account);
        ledger.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        assertEquals(0, balance(account));

        ledger.releaseHold(LedgerKeys.release(id), id, AMOUNT, account);
        assertEquals(5_000, balance(account));
    }

    @Test
    void aBookTransferPaysTheRecipient() {
        var recipient = "customer/" + UUID.randomUUID();
        fund(account);
        ledger.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        ledger.captureHold(LedgerKeys.post(id), id, AMOUNT, recipient);

        assertEquals(5_000, balance(recipient));
    }

    @Test
    void aReturnTakesTheMoneyBackBeforeItIsPaidOutThroughAnotherTransfer() {
        var payout = UUID.randomUUID();
        ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account);
        ledger.fundReturn(LedgerKeys.fundReturn(id), id, AMOUNT, account);
        assertEquals(0, balance(account));

        ledger.reserveHold(LedgerKeys.hold(payout), payout, AMOUNT, LedgerAccounts.returnOf(id));
        ledger.captureHold(LedgerKeys.post(payout), payout, AMOUNT, null);
        assertEquals(0, balance(LedgerAccounts.returnOf(id)));
    }

    @Test
    void aWriteOffNeedsNoMoneyAndHappensOnce() {
        var attempt = UUID.randomUUID();
        var transfer = UUID.randomUUID();
        var amount = new Money(700, Currency.NGN);

        var first = ledger.writeOff(LedgerKeys.writeOff(attempt, 1), transfer, amount);

        assertEquals(first, ledger.writeOff(LedgerKeys.writeOff(attempt, 1), transfer, amount));
    }

    @Test
    void aLossCanBeTakenBackOnce() {
        var attempt = UUID.randomUUID();
        ledger.writeOff(LedgerKeys.writeOff(attempt, 1), attempt, AMOUNT);

        var first = ledger.reverseWriteOff(LedgerKeys.reverseWriteOff(attempt, 1), attempt, AMOUNT);

        assertEquals(first, ledger.reverseWriteOff(LedgerKeys.reverseWriteOff(attempt, 1), attempt, AMOUNT));
    }

    /** The provider took back a payment it had reported as paid, so the customer can spend the money again. */
    @Test
    void aRefundGivesTheCustomerTheMoneyBackOnce() {
        ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account);
        var paid = UUID.randomUUID();
        ledger.reserveHold(LedgerKeys.hold(paid), paid, AMOUNT, account);
        ledger.captureHold(LedgerKeys.post(paid), paid, AMOUNT, null);

        var first = ledger.refund(LedgerKeys.refund(paid), paid, AMOUNT, account);
        assertEquals(first, ledger.refund(LedgerKeys.refund(paid), paid, AMOUNT, account));

        var next = UUID.randomUUID();
        ledger.reserveHold(LedgerKeys.hold(next), next, AMOUNT, account);
        assertThrows(FundsRefusedException.class, () -> ledger.reserveHold(LedgerKeys.hold(id), id, new Money(1, Currency.NGN), account));
    }

    @Test
    void aSpentCreditCannotBeReturned() {
        ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account);
        var spend = UUID.randomUUID();
        ledger.reserveHold(LedgerKeys.hold(spend), spend, AMOUNT, account);

        assertThrows(FundsRefusedException.class,
                () -> ledger.fundReturn(LedgerKeys.fundReturn(id), id, AMOUNT, account));
    }

    @Test
    void racingPaymentsCannotSpendTheSameMoneyTwice() throws Exception {
        fund(account);
        Callable<Boolean> spend = () -> {
            var transfer = UUID.randomUUID();
            try {
                ledger.reserveHold(LedgerKeys.hold(transfer), transfer, AMOUNT, account);
                return true;
            } catch (FundsRefusedException refused) {
                return false;
            }
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var won = 0;
            for (var attempt : executor.invokeAll(IntStream.range(0, 12).mapToObj(index -> spend).toList())) {
                won += attempt.get() ? 1 : 0;
            }
            assertEquals(1, won);
        }
        assertEquals(0, balance(account));
    }

    @Test
    void aRaceOnOneKeyPostsOnce() throws Exception {
        fund(account);
        fund(account);
        Callable<Object> hold = () -> ledger.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var attempt : executor.invokeAll(IntStream.range(0, 12).mapToObj(index -> hold).toList())) {
                attempt.get();
            }
        }
        assertEquals(5_000, balance(account));
    }

    @Test
    void aKeyUsedForAnotherAmountIsAnError() {
        fund(account);
        ledger.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account);
        assertThrows(IllegalStateException.class,
                () -> ledger.reserveHold(LedgerKeys.hold(id), id, new Money(1, AMOUNT.currency()), account));
    }

    @Test
    void aKeyUsedForAnotherRecipientIsAnError() {
        ledger.escrow(LedgerKeys.escrow(id), id, AMOUNT);
        ledger.settle(LedgerKeys.settle(id), id, AMOUNT, account);
        assertThrows(IllegalStateException.class, () -> ledger.settle(LedgerKeys.settle(id), id, AMOUNT, account + "-other"));
    }

    @Test
    void accountsThatLookAlikeStayApart() {
        ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, id + ":a");
        assertEquals(0, balance(id + "_a"));
        assertEquals(0, balance(id + "_3aa"));
        assertEquals(5_000, balance(id + ":a"));
    }

    @Test
    void anOutageIsNotARefusal() {
        var down = new FormanceCoreBanking(URI.create("http://127.0.0.1:1"), "contract", Duration.ofSeconds(1));
        var failure = assertThrows(RuntimeException.class, () -> down.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account));
        assertFalse(failure instanceof FundsRefusedException);
    }

    private static long balance(String account) {
        return ledger.balance(account, AMOUNT.currency());
    }
}
