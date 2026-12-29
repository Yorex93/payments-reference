package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.ProviderSwitchCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Staff stop a provider on one instance; every instance has to stop. */
class ProviderStopTest {
    private final TestClock clock = new TestClock();
    private final PaymentStores shared = PaymentStores.inMemory(new InMemoryEventLog(), clock);
    private final SyncNipProvider first = new SyncNipProvider("demo-ng-first");
    private final SyncNipProvider second = new SyncNipProvider("demo-ng-second");
    private final PaymentsComposition here = instance();
    private final PaymentsComposition elsewhere = instance();

    @Test
    void aStoppedProviderGetsNothingNewAnywhereUntilItIsStarted() {
        change(true);
        elsewhere.staffProviders().refresh();

        assertEquals("demo-ng-second", providerOf(pay(here)));
        assertEquals("demo-ng-second", providerOf(pay(elsewhere)));
        assertEquals("demo-ng-second", providerOf(pay(instance())), "an instance that starts during the incident knows");

        change(false);
        assertEquals("demo-ng-first", providerOf(pay(here)));
    }

    private void change(boolean stop) {
        here.staffProviders().change(new ProviderSwitchCommand("demo-ng-first", stop, "demo-officer", "DEMO"));
    }

    private static String providerOf(Transfer transfer) {
        assertEquals(TransferState.COMPLETED, transfer.state());
        return transfer.attempts().getLast().providerCode();
    }

    private Transfer pay(PaymentsComposition platform) {
        first.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        second.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey(UUID.randomUUID().toString()), TransferProfile.CUSTOMER, "demo-source", Market.NG));
    }

    private PaymentsComposition instance() {
        return PaymentsComposition.builder().clock(clock).stores(shared).provider(first).provider(second)
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate("demo-ng-first", Market.NG, Fixtures.NG_BANK, 0, 10),
                        Fixtures.candidate("demo-ng-second", Market.NG, Fixtures.NG_BANK, 1, 10)))
                .build();
    }
}
