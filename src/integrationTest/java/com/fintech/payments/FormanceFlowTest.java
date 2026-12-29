package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Whole payments against a ledger that keeps balances. Delivery is left to the relay, as in production. */
@Testcontainers(disabledWithoutDocker = true)
class FormanceFlowTest {
    private static final Money AMOUNT = new Money(75_000, Market.NG.currency());
    private static FormanceCoreBanking ledger;

    private final String run = UUID.randomUUID().toString();
    private final String terminal = "terminal-" + run;
    private final String personal = "personal-" + run;
    private final String merchant = "merchant-" + run;
    private final ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip")
            .scriptSubmit(new ProviderOutcome.Succeeded("demo-ref-" + run));
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .ledger(ledger)
            .deliverInBackground()
            .provider(nip)
            .inboundProvider(new NgPosInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, terminal, new ResolvedAccount(terminal, merchant,
                    new DestinationPolicy("POS_TERMINAL", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, merchant)))
            .account(Market.NG, "recipient-" + run, Fixtures.account("recipient-" + run))
            .account(Market.NG, personal, new ResolvedAccount(personal, personal,
                    new DestinationPolicy("VIRTUAL_ACCOUNT", "demo-owner", AcceptanceRequirement.NONE, personal)))
            .build();

    @BeforeAll
    static void connect() {
        ledger = new FormanceCoreBanking(FormanceContainer.url(), "flows", Duration.ofSeconds(10));
        ledger.createLedger();
    }

    @Test
    void receivedMoneyCanBeSentOnceAndOnlyOnce() {
        receive(personal);
        platform.workers().relayOutbox();
        assertEquals(75_000, balance(personal));

        assertEquals(TransferState.COMPLETED, send("first", TransferProfile.CUSTOMER, "0001112223").state());
        var second = send("second", TransferProfile.CUSTOMER, "0001112223");
        platform.workers().relayOutbox();

        assertEquals(TransferState.REJECTED, second.state());
        assertEquals("INSUFFICIENT_FUNDS", second.failureReason());
        assertEquals(1, nip.submitCount());
        assertEquals(0, balance(personal));
    }

    @Test
    void aBookTransferReachesTheRecipient() {
        receive(personal);
        platform.workers().relayOutbox();
        var recipient = "recipient-" + run;

        send("book", TransferProfile.INTERNAL, recipient);
        platform.workers().relayOutbox();

        assertEquals(75_000, balance(recipient));
        assertEquals(1, platform.internalCredits().all().size());
    }

    @Test
    void aRejectedPosPaymentIsPaidBackFromEscrow() {
        var waiting = receive(terminal);

        var rejected = platform.api().reject(waiting.id(), waiting.version(), "wrong amount");
        platform.workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, assertInstanceOf(DecisionResult.Applied.class, rejected).credit().state());
        assertEquals(1, nip.submitCount());
        assertEquals(0, balance(merchant));
        assertEquals(0, balance(LedgerAccounts.returnOf(waiting.id())));
    }

    @Test
    void anAcceptedPosPaymentCanBeReturnedBeforeTheRelayHasSettledIt() {
        var waiting = receive(terminal);
        var accepted = assertInstanceOf(DecisionResult.Applied.class,
                platform.api().accept(waiting.id(), waiting.version(), "demo-merchant")).credit();

        returned(accepted);
        assertEquals(0, balance(merchant));
    }

    @Test
    void aCreditCanBeReturnedBeforeTheRelayHasPostedIt() {
        returned(receive(personal));
        assertEquals(0, balance(personal));
    }

    private void returned(IncomingCredit credit) {
        var result = platform.api().requestReturn(credit.id(), credit.version(), "sent by mistake");
        platform.workers().relayOutbox();

        assertEquals(IncomingCreditState.RETURNED, assertInstanceOf(DecisionResult.Applied.class, result).credit().state());
        assertEquals(1, nip.submitCount());
        assertEquals(0, platform.workers().backlog().messages());
    }

    private Transfer send(String key, TransferProfile profile, String recipient) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, recipient), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), profile, personal, Market.NG));
    }

    private IncomingCredit receive(String account) {
        return platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "ref-" + UUID.randomUUID(), AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887"), account, Fixtures.stamp(Market.NG),
                Instant.now()));
    }

    private static long balance(String account) {
        return ledger.balance(account, AMOUNT.currency());
    }
}
