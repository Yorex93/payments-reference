package com.fintech.payments;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.eg.EgyptianAchProvider;
import com.fintech.payments.providers.eg.EgyptianInboundAdapter;
import com.fintech.payments.providers.eg.EgyptianSchemeReturnStrategy;
import com.fintech.payments.providers.eg.InstaPayProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins Egypt: instant push versus batch acceptance, inbound address checks, and a
 * scheme return ({@code DEMO-EG-SCHEME-RETURN}) that does not open an outbound transfer.
 */
class EgNorthAfricaTest {
    private static final String ACCOUNT = "demo-eg-account-1";

    @Test
    void instantAndBatchOutboundUseTheSameTransferAggregate() {
        var instapay = new InstaPayProvider()
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-eg-instant-ref"))
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-eg-alias-ref"));
        var ach = new EgyptianAchProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-eg-ach-ack"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(instapay)
                .provider(ach)
                .policy(Fixtures.priority(
                        Market.EG,
                        true,
                        Fixtures.candidate(instapay.providerCode(), Market.EG, Fixtures.EG_INSTANT, 0, 8),
                        Fixtures.candidate(ach.providerCode(), Market.EG, Fixtures.EG_BATCH, 1, 4)
                ))
                .build();

        var iban = send(platform, new Destination.EgyptianIban(Fixtures.EG_INSTANT, "EG00DEMOACCOUNT0001"), "demo-eg-iban");
        var alias = send(platform, new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.user@instapay.example"), "demo-eg-ipa");
        var batch = send(platform, new Destination.EgyptianIban(Fixtures.EG_BATCH, "EG00DEMOBATCH0001"), "demo-eg-ach");

        assertEquals(Transfer.class, iban.getClass());
        assertEquals(Transfer.class, alias.getClass());
        assertEquals(TransferState.COMPLETED, iban.state());
        assertEquals(TransferState.COMPLETED, alias.state());
        assertEquals(TransferState.PENDING, batch.state());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(batch.id())));
        assertTrue(!platform.ledger().applied(LedgerKeys.post(batch.id())));

        var settled = platform.callbacks().onOutboundCallback(
                ach.providerCode(),
                batch.providerReference(),
                new ProviderOutcome.Succeeded("demo-eg-ach-settled")
        );
        assertEquals(TransferState.COMPLETED, settled.state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(batch.id())));
        assertEquals(0, platform.transfers().all().stream().filter(transfer -> transfer.profile() == TransferProfile.RETURN).count());
    }

    @Test
    void schemeReturnDoesNotCreateAnOutboundTransfer() {
        var strategy = new EgyptianSchemeReturnStrategy();
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .strategy(strategy)
                .inboundProvider(new EgyptianInboundAdapter())
                .account(Market.EG, ACCOUNT, personal(ACCOUNT))
                .build();
        var adapter = new EgyptianInboundAdapter();
        var payer = new Destination.EgyptianIpa(Fixtures.EG_INSTANT, "demo.payer@instapay.example");
        var first = message(EgyptianInboundAdapter.INSTANT, "demo-eg-in-1", payer);
        var repeat = message(EgyptianInboundAdapter.INSTANT, "demo-eg-in-1", payer);
        var batchItem = message(EgyptianInboundAdapter.ACH, "demo-eg-in-2", new Destination.EgyptianIban(Fixtures.EG_BATCH, "EG00DEMOPAYER0001"));
        var imported = adapter.importBatch(List.of(first, batchItem, repeat));
        assertEquals(3, imported.size());

        var credit = platform.receiveIncomingCredit().receive(imported.get(0));
        var duplicate = platform.receiveIncomingCredit().receive(imported.get(2));
        var batchCredit = platform.receiveIncomingCredit().receive(imported.get(1));
        assertEquals(credit.id(), duplicate.id());
        assertEquals(IncomingCreditState.CREDITED, credit.state());
        assertEquals(IncomingCreditState.CREDITED, batchCredit.state());
        assertEquals(2, platform.credits().all().size());

        var before = platform.transfers().all().size();
        var decision = platform.api().requestReturn(credit.id(), credit.version(), "DEMO_CUSTOMER_RETURN");
        assertInstanceOf(DecisionResult.Applied.class, decision);
        var returned = decision.credit();
        assertEquals(IncomingCreditState.RETURNED, returned.state());
        assertEquals(EgyptianSchemeReturnStrategy.MECHANISM, returned.creditReturn().mechanism());
        assertEquals(EgyptianSchemeReturnStrategy.DEMO_MESSAGE, returned.creditReturn().schemeMessageType());
        assertNull(returned.creditReturn().returnTransferId());
        assertEquals(before, platform.transfers().all().size());
        assertEquals(1, strategy.sent().size());
        assertTrue(platform.ledger().applied(LedgerKeys.credit(credit.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.fundReturn(credit.id())));
        assertEquals(IncomingCredit.class, returned.getClass());
    }

    private static Transfer send(PaymentsComposition platform, Destination destination, String key) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.EG, "demo-caller", new Money(50_000, Market.EG.currency()), destination, "API", Fixtures.stamp(Market.EG)));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), TransferProfile.CUSTOMER, "demo-source-eg", Market.EG));
    }

    private static RawInboundMessage message(String method, String providerRef, Destination payer) {
        return new RawInboundMessage(
                EgyptianInboundAdapter.CODE,
                Market.EG,
                method,
                providerRef,
                new Money(42_000, Market.EG.currency()),
                payer,
                ACCOUNT,
                Fixtures.stamp(Market.EG),
                Fixtures.CLOCK.instant()
        );
    }

    private static ResolvedAccount personal(String account) {
        return new ResolvedAccount(account, "demo-eg-beneficiary",
                new DestinationPolicy("PERSONAL", "demo-eg-owner", AcceptanceRequirement.NONE, account));
    }
}
