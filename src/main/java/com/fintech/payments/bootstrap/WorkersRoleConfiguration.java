package com.fintech.payments.bootstrap;

import com.fintech.payments.ports.OutboxPort;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Gauge;
import com.fintech.payments.roles.PaymentsWorkers;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Activates the workers role. The short delay bounds how long a posting waits when the
 * flows leave delivery to the workers; a pass with nothing ready is one cheap query.
 */
@Configuration
@Profile({"workers", "local"})
@EnableScheduling
public class WorkersRoleConfiguration {
    private final PaymentsWorkers workers;
    /** Null when the last measurement failed, so that a dashboard shows a gap and not an old number. */
    private volatile OutboxPort.Backlog backlog;

    public WorkersRoleConfiguration(PaymentsWorkers workers, MeterRegistry meters) {
        this.workers = workers;
        Gauge.builder("payments.outbox.messages", () -> backlog == null ? Double.NaN : backlog.messages())
                .description("Messages waiting for the relay")
                .register(meters);
        TimeGauge.builder("payments.outbox.oldest", () -> backlog == null ? Double.NaN : backlog.oldest().toMillis(), TimeUnit.MILLISECONDS)
                .description("Age of the oldest message about money. Keeps growing when some is stuck")
                .register(meters);
        TimeGauge.builder("payments.outbox.others.oldest", () -> backlog == null ? Double.NaN : backlog.oldestOther().toMillis(), TimeUnit.MILLISECONDS)
                .description("Age of the oldest message for a terminal or for what customers see")
                .register(meters);
    }

    @Scheduled(fixedDelay = 200)
    public void relayOutbox() {
        workers.startRelay();
    }

    /** On a schedule and not per scrape, because it counts the whole outbox. */
    @Scheduled(fixedDelay = 15_000)
    public OutboxPort.Backlog measureBacklog() {
        try {
            backlog = workers.backlog();
        } catch (RuntimeException failure) {
            backlog = null;
            throw failure;
        }
        return backlog;
    }
}
