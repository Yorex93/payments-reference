package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.roles.PaymentsScheduler;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins that scheduled work does not run one payment at a time or reread the whole history. */
class SchedulerScaleTest {
    private static final int PAYMENTS = 6;
    private final TestClock clock = new TestClock();
    private final SlowStatus provider = new SlowStatus();
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock)
            .provider(provider)
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @Test
    void statusChecksRunTogetherAndOneFailureDoesNotStopTheRest() {
        for (var index = 0; index < PAYMENTS; index++) {
            confirm("demo-status-" + index);
        }

        platform.scheduler().runStatusChecks(clock.instant().plusSeconds(10));

        var states = platform.transfers().all().stream().map(transfer -> transfer.state()).toList();
        assertEquals(PAYMENTS - 1, states.stream().filter(TransferState.COMPLETED::equals).count(), states.toString());
    }

    @Test
    void driftRepairLooksOnlyAtRecentChanges() {
        confirm("demo-old");
        clock.advance(Duration.ofHours(2));
        confirm("demo-new");

        var recent = new ArrayList<Transfer>();
        platform.transfers().eachUpdatedSince(clock.instant().minus(Duration.ofMinutes(15)), recent::add);
        assertEquals(1, recent.size());
        assertEquals(2, platform.transfers().all().size());
        assertEquals(new PaymentsScheduler.RepairReport(0, 0, 0), platform.scheduler().repairCustomerPayments(clock.instant().minus(Duration.ofMinutes(15))));
    }

    private void confirm(String key) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        var transfer = platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
        assertEquals(TransferState.PENDING, transfer.state());
    }

    /** Each status query waits for all the others, so running them one by one would time out. */
    private static final class SlowStatus implements OutboundProviderPort {
        private final CyclicBarrier together = new CyclicBarrier(PAYMENTS);

        @Override
        public String providerCode() {
            return "demo-ng-nip";
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            return new ProviderOutcome.Accepted("demo-ack");
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            int arrival;
            try {
                arrival = together.await(3, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new IllegalStateException("queried alone", failure);
            }
            if (arrival == 0) {
                throw new IllegalStateException("demo status endpoint down");
            }
            return new ProviderOutcome.Succeeded("demo-ref");
        }
    }
}
