package com.fintech.payments;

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
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;
import com.fintech.payments.providers.za.PayShapProvider;
import com.fintech.payments.providers.za.SouthAfricanEftProvider;
import com.fintech.payments.providers.za.SouthAfricanInboundAdapter;
import com.fintech.payments.providers.za.SouthAfricanSchemeReturnStrategy;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins South Africa: instant proxy versus batch EFT, inbound address checks, and a
 * scheme return ({@code DEMO-ZA-SCHEME-RETURN}) that does not open an outbound transfer.
 */
class ZaSouthernAfricaTest {
    private static final String ACCOUNT = "demo-za-account-1";

    @Test
    void payShapAndEftUseTheSameTransferAggregate() {
        var payshap = new PayShapProvider().scriptSubmit(new ProviderOutcome.Succeeded("demo-za-rtc-ref"));
        var eft = new SouthAfricanEftProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-za-eft-ack"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(payshap)
                .provider(eft)
                .policy(Fixtures.priority(
                        Market.ZA,
                        true,
                        Fixtures.candidate(payshap.providerCode(), Market.ZA, Fixtures.ZA_INSTANT, 0, 12),
                        Fixtures.candidate(eft.providerCode(), Market.ZA, Fixtures.ZA_BATCH, 1, 3)
                ))
                .build();

        var instant = send(platform, new Destination.SouthAfricanShapId(Fixtures.ZA_INSTANT, "demo-shap-1001"), "demo-za-shap");
        var batch = send(platform, new Destination.SouthAfricanBankAccount(Fixtures.ZA_BATCH, "0000000001", "000000"), "demo-za-eft");
        assertEquals(Transfer.class, instant.getClass());
        assertEquals(Transfer.class, batch.getClass());
        assertEquals(TransferState.COMPLETED, instant.state());
        assertEquals(TransferState.PENDING, batch.state());
        assertEquals("000000/0000000001", batch.destination().identifier());

        var settled = platform.callbacks().onOutboundCallback(
                eft.providerCode(),
                batch.providerReference(),
                new ProviderOutcome.Succeeded("demo-za-eft-settled")
        );
        assertEquals(TransferState.COMPLETED, settled.state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(instant.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.post(batch.id())));
        assertEquals(0, platform.transfers().all().stream().filter(transfer -> transfer.profile() == TransferProfile.RETURN).count());
    }

    @Test
    void schemeReturnDoesNotChangeTheCreditAggregate() {
        var strategy = new SouthAfricanSchemeReturnStrategy();
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .strategy(strategy)
                .inboundProvider(new SouthAfricanInboundAdapter())
                .account(Market.ZA, ACCOUNT, new ResolvedAccount(
                        ACCOUNT,
                        "demo-za-beneficiary",
                        new DestinationPolicy("PERSONAL", "demo-za-owner", AcceptanceRequirement.NONE, ACCOUNT)
                ))
                .build();
        var adapter = new SouthAfricanInboundAdapter();
        var shapPayer = new Destination.SouthAfricanShapId(Fixtures.ZA_INSTANT, "demo-shap-payer");
        var bankPayer = new Destination.SouthAfricanBankAccount(Fixtures.ZA_BATCH, "0000000099", "000111");
        var imported = adapter.importBatch(List.of(
                message(SouthAfricanInboundAdapter.PAYSHAP, "demo-za-in-1", shapPayer),
                message(SouthAfricanInboundAdapter.EFT, "demo-za-in-2", bankPayer),
                message(SouthAfricanInboundAdapter.PAYSHAP, "demo-za-in-1", shapPayer)
        ));
        var instant = platform.callbacks().onInbound(raw(imported.get(0)));
        var duplicate = platform.receiveIncomingCredit().receive(imported.get(2));
        var eft = platform.receiveIncomingCredit().receive(imported.get(1));
        assertEquals(instant.id(), duplicate.id());
        assertEquals(IncomingCreditState.CREDITED, instant.state());
        assertEquals(IncomingCreditState.CREDITED, eft.state());

        var returned = platform.api().requestReturn(eft.id(), eft.version(), "DEMO_SCHEME_RETURN").credit();
        assertEquals(IncomingCredit.class, returned.getClass());
        assertEquals(IncomingCreditState.RETURNED, returned.state());
        assertEquals(SouthAfricanSchemeReturnStrategy.DEMO_MESSAGE, returned.creditReturn().schemeMessageType());
        assertNull(returned.creditReturn().returnTransferId());
        assertTrue(platform.transfers().all().isEmpty());
        assertEquals(1, strategy.sent().size());
        assertTrue(platform.ledger().applied(LedgerKeys.fundReturn(eft.id())));
    }

    private static Transfer send(PaymentsComposition platform, Destination destination, String key) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.ZA, "demo-caller", new Money(80_000, Market.ZA.currency()), destination, "API", Fixtures.stamp(Market.ZA)));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey(key), TransferProfile.CUSTOMER, "demo-source-za", Market.ZA));
    }

    private static RawInboundMessage message(String method, String providerRef, Destination payer) {
        return new RawInboundMessage(
                SouthAfricanInboundAdapter.CODE,
                Market.ZA,
                method,
                providerRef,
                new Money(33_000, Market.ZA.currency()),
                payer,
                ACCOUNT,
                Fixtures.stamp(Market.ZA),
                Fixtures.CLOCK.instant()
        );
    }

    private static RawInboundMessage raw(ReceiveCommand command) {
        return new RawInboundMessage(
                command.provider(),
                command.market(),
                command.method(),
                command.providerRef(),
                command.amount(),
                command.payer(),
                command.destinationAccountRef(),
                command.stamp(),
                command.receivedAt()
        );
    }
}
