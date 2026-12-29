package com.fintech.payments;

import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.providers.ke.MpesaB2cProvider;
import com.fintech.payments.providers.ke.MpesaInboundAdapter;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Money that Kenya cannot deliver goes back to the payer's wallet. */
class KenyaReturnTest {
    private final TestClock clock = new TestClock();
    private final MpesaB2cProvider mpesa = new MpesaB2cProvider();
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(mpesa)
            .inboundProvider(new MpesaInboundAdapter())
            .policy(Fixtures.priority(Market.KE, true, Fixtures.candidate(mpesa.providerCode(), Market.KE, Fixtures.KE_WALLET, 0, 10)))
            .build();

    @Test
    void anUnmatchedPaymentIsPaidBackToTheWalletItCameFrom() {
        var payer = new Destination.KenyanMpesaWallet(Fixtures.KE_WALLET, "254700000001");
        var credit = platform.callbacks().onInbound(new RawInboundMessage(MpesaInboundAdapter.CODE, Market.KE, MpesaInboundAdapter.C2B,
                "demo-ke-ref", new Money(5_000, Market.KE.currency()), payer, "nobody", Fixtures.stamp(Market.KE), clock.instant()));
        mpesa.scriptSubmit(new ProviderOutcome.Accepted("demo-ack"));

        platform.staffCredits().giveBack(new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "no such account"));
        assertEquals(payer, mpesa.submits().getFirst().destination());
        var payout = platform.transfers().all().getFirst();
        platform.callbacks().onOutboundCallback(mpesa.providerCode(), payout.providerReference(), new ProviderOutcome.Succeeded("demo-paid"));
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();

        assertEquals(IncomingCreditState.RETURNED, platform.credits().get(credit.id()).state());
        assertTrue(platform.ledger().applied(LedgerKeys.post(payout.id())));
    }
}
