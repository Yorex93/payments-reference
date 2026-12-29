package com.fintech.payments;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A return paid by a transfer whose provider answers later. */
class AsyncReturnTest {
    private final TestClock clock = new TestClock();
    private final ScriptedOutboundProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(nip)
            .inboundProvider(new NgPosInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, "demo-terminal", new ResolvedAccount("demo-terminal", "demo-merchant",
                    new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-merchant")))
            .build();

    @Test
    void theReturnCompletesOnceItsPayoutDoes() {
        nip.scriptSubmit(new ProviderOutcome.Accepted("demo-ack"));
        var credit = reject();
        assertEquals(CreditReturnState.SUBMITTED, credit.creditReturn().state());

        later();
        assertEquals(credit, stored(credit), "nothing changed, so nothing is written");
        assertEquals(1, platform.transfers().all().size());

        nip.scriptStatus(new ProviderOutcome.Succeeded("demo-done"));
        platform.scheduler().runStatusChecks(clock.instant().plusSeconds(10));
        later();

        assertEquals(IncomingCreditState.RETURNED, stored(credit).state());
        assertEquals(1, nip.submitCount());
    }

    @Test
    void theReturnFailsIfItsPayoutDoes() {
        nip.scriptSubmit(new ProviderOutcome.Unknown("TIMEOUT"));
        var credit = reject();
        assertEquals(CreditReturnState.UNKNOWN, credit.creditReturn().state());

        nip.scriptStatus(new ProviderOutcome.Failed(false, "DECLINED"));
        platform.scheduler().runStatusChecks(clock.instant().plusSeconds(10));
        later();

        assertEquals(CreditReturnState.FAILED, stored(credit).creditReturn().state());
        assertEquals(1, nip.submitCount());
    }

    @Test
    void aRefusedPayoutIsAFailureNotAnUnknown() {
        platform.screening().setOutbound(ScreeningAdvice.BLOCK);

        assertEquals(CreditReturnState.FAILED, reject().creditReturn().state());
        assertEquals(0, nip.submitCount());
    }

    private void later() {
        clock.advance(Duration.ofMinutes(5));
        platform.scheduler().resumeStuckCredits();
    }

    private IncomingCredit stored(IncomingCredit credit) {
        return platform.credits().get(credit.id());
    }

    private IncomingCredit reject() {
        var waiting = platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "demo-ref", new Money(75_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "demo-terminal", Fixtures.stamp(Market.NG), clock.instant()));
        platform.api().reject(waiting.id(), waiting.version(), "wrong amount");
        return stored(waiting);
    }
}
