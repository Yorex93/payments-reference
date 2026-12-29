package com.fintech.payments.bootstrap;

import com.fintech.payments.runtime.OutsideCalls;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;

/** {@code payments.outside}: a timer per system, operation, and outcome. */
record OutsideCallMetrics(MeterRegistry meters) implements OutsideCalls {
    @Override
    public void ended(String system, String operation, String outcome, Duration took) {
        Timer.builder("payments.outside")
                .description("Calls to providers, the ledger, screening, and the account directory")
                .tags("system", system, "operation", operation, "outcome", outcome)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(5))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(meters)
                .record(took);
    }
}
