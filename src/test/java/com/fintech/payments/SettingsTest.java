package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.bootstrap.PaymentsProperties;
import com.fintech.payments.bootstrap.SchedulerRoleConfiguration;
import com.fintech.payments.bootstrap.WorkersRoleConfiguration;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Settings reach the platform, and what an operator has to watch is measured. */
@SpringBootTest(classes = PaymentsApplication.class, properties = {
        "payments.demo.run=false",
        "payments.provider.at-once=50",
        "payments.provider.limits.demo-ng-nip-a=7",
        "payments.relay.at-once=128",
        "payments.hot-accounts=demo-hot-account"
})
class SettingsTest {
    @Autowired
    private PaymentsComposition platform;
    @Autowired
    private PaymentsProperties settings;
    @Autowired
    private MeterRegistry meters;
    @Autowired
    private WorkersRoleConfiguration workers;
    @Autowired
    private SchedulerRoleConfiguration scheduler;

    @Test
    void settingsReachThePlatform() {
        assertEquals(7, platform.bulkhead().availablePermits("demo-ng-nip-a"));
        assertEquals(50, platform.bulkhead().availablePermits("demo-ke-mpesa"));
        assertEquals(128, settings.relay().atOnce());
        assertEquals(32, settings.ledgerCheckAtOnce());
        assertEquals(Duration.ofMinutes(2), settings.recoverAfter());
        assertEquals(PaymentsComposition.DEMO_RETURN_RETRY_AFTER, settings.returns().retryAfter());
        assertEquals(Duration.ofDays(1), settings.reviewWithin());
        assertEquals(Duration.ofDays(1), settings.giveUpSendingAfter());
    }

    @Test
    void overdueCreditsAreCountedByReason() {
        scheduler.countOverdueCredits();

        for (var reason : List.of("no_account", "in_review", "blocked", "return_failed", "return_unclear")) {
            assertEquals(0, meters.get("payments.credits.overdue").tag("reason", reason).gauge().value());
        }
    }

    @Test
    void overdueTransfersAreCountedByReason() {
        scheduler.countOverdueTransfers();

        for (var reason : List.of("no_answer", "not_confirmed", "paid_after_failure")) {
            assertEquals(0, meters.get("payments.transfers.overdue").tag("reason", reason).gauge().value());
        }
        assertEquals(Duration.ofDays(5), settings.confirmWithin());
    }

    @Test
    void callsToTheOutsideAreTimedByWhoAnsweredAndHow() {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Currency.NGN),
                new Destination.NigerianBankAccount(new InstitutionId("demo-ng-bank"), "0001112223"), "API", Fixtures.stamp(Market.NG)));
        platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey("demo-metrics"),
                TransferProfile.CUSTOMER, "demo-hot-account", Market.NG));

        assertEquals(1, meters.get("payments.outside").tags("system", "demo-ng-nip-a", "operation", "submit").timer().count());
        assertEquals(1, meters.get("payments.outside").tags("system", "ledger", "operation", "reserve_hold", "outcome", "ok").timer().count());
        assertTrue(meters.get("payments.outside").tags("system", "screening").timer().count() > 0);
    }

    @Test
    void aBusyAccountIsSpreadAndRefusedMessagesAreCounted() {
        assertTrue(platform.megaMerchants().flagged("demo-hot-account"));
        scheduler.countRefusedMessages();
        assertEquals(0, meters.get("payments.callbacks.refused").gauge().value());
    }

    @Test
    void howFarAPeriodicJobIsBehindIsMeasured() {
        scheduler.compareWithLedger();
        scheduler.repairDrift();
        scheduler.measureJobs();

        var compared = meters.get("payments.jobs.behind").tag("job", "compare_with_ledger").timeGauge().value(TimeUnit.MINUTES);
        assertTrue(compared >= 14 && compared < 20, "it leaves the relay 15 minutes: " + compared);
        assertTrue(meters.get("payments.jobs.behind").tag("job", "repair_customer_payments").timeGauge().value(TimeUnit.MINUTES) < 5);
    }

    @Test
    void theRelayBacklogAndRefusedCallsAreMeasured() {
        workers.measureBacklog();

        assertEquals(0, meters.get("payments.outbox.messages").gauge().value());
        assertEquals(0, meters.get("payments.outbox.oldest").timeGauge().value(TimeUnit.SECONDS));
        assertEquals(0, meters.get("payments.provider.refused").functionCounter().count());
        assertTrue(workers.measureBacklog().oldest().isZero());
    }
}
