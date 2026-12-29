package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.IdempotencyKeyReusedException;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Answering a new payment with an old one would tell the caller that it was paid. */
class IdempotencyKeyReuseTest {
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(Fixtures.CLOCK)
            .provider(nip)
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @Test
    void theSamePaymentIsAnsweredWithTheFirstResult() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var first = confirm(1_000, "0001112223", "demo-source");

        assertEquals(first, confirm(1_000, "0001112223", "demo-source"));
        assertEquals(1, nip.submitCount());
    }

    @Test
    void anotherPaymentUnderTheSameKeyIsRefused() {
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        confirm(1_000, "0001112223", "demo-source");

        assertThrows(IdempotencyKeyReusedException.class, () -> confirm(999_000, "0001112223", "demo-source"));
        assertThrows(IdempotencyKeyReusedException.class, () -> confirm(1_000, "0009998887", "demo-source"));
        assertThrows(IdempotencyKeyReusedException.class, () -> confirm(1_000, "0001112223", "demo-other-source"));
        assertEquals(1, nip.submitCount());
    }

    private Transfer confirm(long amount, String account, String source) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(amount, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, account), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey("demo-one-key"), TransferProfile.CUSTOMER, source, Market.NG));
    }
}
