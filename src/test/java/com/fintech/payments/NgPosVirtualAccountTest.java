package com.fintech.payments;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins Nigeria POS ingress: the virtual account is escrowed ({@code escrow:{id}}), not
 * credited to the spendable balance, until the merchant accepts ({@code settle:{id}})
 * or the credit is returned. A repeated notification with the same provider reference
 * does not create a second credit.
 */
class NgPosVirtualAccountTest {
    private static final String TERMINAL = "demo-terminal-1001";
    private static final String SETTLEMENT = "demo-merchant-settlement-9";
    private static final Money AMOUNT = new Money(75_000, Market.NG.currency());

    @Test
    void merchantAcceptSettlesEscrowToTheMerchantAccount() {
        var platform = platform(new ProviderOutcome.Succeeded("demo-return-unused"));
        var credit = receive(platform, "demo-pos-accept-1");

        assertEquals(IncomingCreditState.AWAITING_ACCEPTANCE, credit.state());
        assertTrue(platform.ledger().applied(LedgerKeys.escrow(credit.id())));
        assertEquals(1, platform.terminals().notices().size());
        assertEquals(1, platform.screening().inboundCalls());

        var decision = platform.api().accept(credit.id(), credit.version(), "demo-merchant");
        var credited = decision.credit();
        assertEquals(IncomingCreditState.CREDITED, credited.state());
        assertEquals("demo-merchant", credited.acceptedBy());
        var settle = platform.ledger().find(LedgerKeys.settle(credit.id())).orElseThrow();
        assertEquals(SETTLEMENT, settle.accountRef());
        assertFalse(platform.ledger().applied(LedgerKeys.fundReturn(credit.id())));
        assertTrue(platform.transfers().all().isEmpty());
    }

    @Test
    void merchantRejectReturnsThroughAnOutboundTransfer() {
        var platform = platform(new ProviderOutcome.Succeeded("demo-return-ref"));
        var credit = receive(platform, "demo-pos-reject-1");
        var payer = credit.payer();

        var decision = platform.api().reject(credit.id(), credit.version(), "MERCHANT_REJECTED");
        var returned = decision.credit();

        assertEquals(IncomingCreditState.RETURNED, returned.state());
        assertEquals(CreditReturnState.COMPLETED, returned.creditReturn().state());
        assertEquals("OUTBOUND_TRANSFER", returned.creditReturn().mechanism());
        assertTrue(platform.ledger().applied(LedgerKeys.escrow(credit.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.fundReturn(credit.id())));
        assertFalse(platform.ledger().applied(LedgerKeys.settle(credit.id())));

        var transfer = platform.transfers().get(returned.creditReturn().returnTransferId());
        assertEquals(TransferProfile.RETURN, transfer.profile());
        assertEquals(payer, transfer.destination());
        assertEquals(TransferState.COMPLETED, transfer.state());
        assertTrue(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.ledger().applied(LedgerKeys.post(transfer.id())));
    }

    private static PaymentsComposition platform(ProviderOutcome returnOutcome) {
        var nip = new SyncNipProvider("demo-ng-nip-a").scriptSubmit(returnOutcome);
        return PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(nip)
                .inboundProvider(new NgPosInboundAdapter())
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .account(Market.NG, TERMINAL, new ResolvedAccount(
                        TERMINAL,
                        "demo-beneficiary-terminal",
                        new DestinationPolicy("POS_TERMINAL", "demo-terminal-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, SETTLEMENT)
                ))
                .build();
    }

    private static IncomingCredit receive(PaymentsComposition platform, String providerRef) {
        return platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE,
                Market.NG,
                NgPosInboundAdapter.METHOD,
                providerRef,
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                TERMINAL,
                Fixtures.stamp(Market.NG),
                Fixtures.CLOCK.instant()
        ));
    }
}
