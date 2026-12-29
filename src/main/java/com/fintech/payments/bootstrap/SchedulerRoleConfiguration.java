package com.fintech.payments.bootstrap;

import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.roles.PaymentsScheduler;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Activates the scheduler role: status queries, recovery of stuck transfers and credits, acceptance timeouts, drift repair, and
 * the counts of credits and transfers that wait for staff.
 */
@Configuration
@Profile({"scheduler", "local"})
@EnableScheduling
public class SchedulerRoleConfiguration implements SchedulingConfigurer {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulerRoleConfiguration.class);
    private static final Duration RECOVERY_DELAY = Duration.ofSeconds(5);

    private final PaymentsScheduler scheduler;
    private final ProviderMessageLog messages;
    /** Null when the last count failed, so that a dashboard shows a gap and not an old number. */
    private volatile Map<CreditAttention.Reason, Long> overdueCredits;
    private volatile Long ledgerMismatches;
    private volatile Long refusedMessages;
    private volatile Map<TransferAttention.Reason, Long> overdueTransfers;
    private volatile Map<String, Duration> behind = Map.of();

    public SchedulerRoleConfiguration(PaymentsScheduler scheduler, ProviderMessageLog messages, MeterRegistry meters) {
        this.scheduler = scheduler;
        this.messages = messages;
        Gauge.builder("payments.callbacks.refused", () -> refusedMessages == null ? Double.NaN : refusedMessages)
                .description("Provider messages the service could not use and nobody has dealt with")
                .register(meters);
        Gauge.builder("payments.ledger.mismatches", () -> ledgerMismatches == null ? Double.NaN : ledgerMismatches)
                .description("Payments that do not agree with the ledger and that nobody has explained")
                .register(meters);
        for (var job : PaymentsScheduler.CONTINUED_JOBS) {
            TimeGauge.builder("payments.jobs.behind", () -> behind.containsKey(job) ? behind.get(job).toSeconds() : Double.NaN, TimeUnit.SECONDS)
                    .description("Age of the last change that a periodic job has dealt with")
                    .tag("job", job.replace('-', '_'))
                    .register(meters);
        }
        for (var reason : CreditAttention.Reason.values()) {
            Gauge.builder("payments.credits.overdue", () -> overdueCredits == null ? Double.NaN : overdueCredits.getOrDefault(reason, 0L))
                    .description("Credits that have waited too long for a person")
                    .tag("reason", reason.name().toLowerCase(Locale.ROOT))
                    .register(meters);
        }
        for (var reason : TransferAttention.Reason.values()) {
            Gauge.builder("payments.transfers.overdue", () -> overdueTransfers == null ? Double.NaN : overdueTransfers.getOrDefault(reason, 0L))
                    .description("Transfers whose provider does not settle them, so a person has to")
                    .tag("reason", reason.name().toLowerCase(Locale.ROOT))
                    .register(meters);
        }
    }

    // One schedule each, so a slow provider delays only its own status checks.

    @Scheduled(fixedDelay = 5_000)
    public void runStatusChecks() {
        scheduler.startStatusChecks(Instant.now());
    }

    /** At the start of the shutdown. By the time the other jobs have ended, the last answers mostly have come too. */
    @EventListener(ContextClosedEvent.class)
    public void stopStatusChecks() {
        scheduler.stopStatusChecks();
    }

    @PreDestroy
    public void awaitLastStatusAnswers() {
        scheduler.awaitLastStatusAnswers();
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar jobs) {
        for (var state : PaymentsScheduler.TRANSFER_BETWEEN_STEPS) {
            jobs.addFixedDelayTask(() -> scheduler.resumeStuckTransfers(state), RECOVERY_DELAY);
        }
        for (var state : PaymentsScheduler.CREDIT_BETWEEN_STEPS) {
            jobs.addFixedDelayTask(() -> scheduler.resumeStuckCredits(state), RECOVERY_DELAY);
        }
    }

    @Scheduled(fixedDelay = 5_000)
    public void expireAcceptances() {
        scheduler.expireAcceptances(Instant.now());
    }

    @Scheduled(fixedDelay = 60_000)
    public void countOverdueCredits() {
        try {
            var counted = scheduler.overdueCredits();
            if (!counted.isEmpty() && !counted.equals(overdueCredits)) {
                LOG.warn("credits waiting for staff: {}", counted);
            }
            overdueCredits = counted;
        } catch (RuntimeException failure) {
            overdueCredits = null;
            throw failure;
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void countOverdueTransfers() {
        try {
            var counted = scheduler.overdueTransfers();
            if (!counted.isEmpty() && !counted.equals(overdueTransfers)) {
                LOG.warn("transfers waiting for staff: {}", counted);
            }
            overdueTransfers = counted;
        } catch (RuntimeException failure) {
            overdueTransfers = null;
            throw failure;
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void countRefusedMessages() {
        try {
            refusedMessages = messages.countRefused();
        } catch (RuntimeException failure) {
            refusedMessages = null;
            throw failure;
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void measureJobs() {
        try {
            behind = scheduler.behind();
        } catch (RuntimeException failure) {
            behind = Map.of();
            throw failure;
        }
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 60_000)
    public void compareWithLedger() {
        try {
            ledgerMismatches = scheduler.compareWithLedger();
        } catch (RuntimeException failure) {
            ledgerMismatches = null;
            throw failure;
        }
    }

    @Scheduled(fixedDelay = 300_000)
    public void repairDrift() {
        scheduler.repairRecentCustomerPayments();
    }
}
