package com.fintech.payments.bootstrap;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.adapter.spanner.SpannerConnection;
import com.fintech.payments.adapter.spanner.SpannerMigrations;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.roles.PaymentStores;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

/**
 * Real infrastructure, each part switched on by its own property. Without them the
 * application runs on the in-memory doubles.
 */
@Configuration
public class InfrastructureConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(InfrastructureConfiguration.class);

    /** @param database {@code projects/{project}/instances/{instance}/databases/{database}} */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty("payments.spanner.database")
    Spanner spanner(
            @Value("${payments.spanner.database}") String database,
            @Value("${payments.spanner.emulator-host:}") String emulatorHost,
            @Value("${payments.spanner.timeout:10s}") Duration timeout
    ) {
        return SpannerConnection.open(DatabaseId.of(database), emulatorHost, timeout);
    }

    @Bean
    @ConditionalOnProperty("payments.spanner.database")
    PaymentStores paymentStores(
            Spanner spanner,
            @Value("${payments.spanner.database}") String database,
            @Value("${payments.spanner.migrate:false}") boolean migrate
    ) {
        var migrations = new SpannerMigrations(spanner, DatabaseId.of(database));
        if (migrate) {
            LOG.info("applied migrations {}", migrations.migrate());
        }
        migrations.requireCurrent();
        return PaymentStores.spanner(spanner.getDatabaseClient(DatabaseId.of(database)), Clock.systemUTC());
    }

    /**
     * Part of readiness: without its database an instance can do nothing. The ledger is left out,
     * because its outage would take every instance away while callbacks can still be recorded.
     */
    @Bean
    @ConditionalOnProperty("payments.spanner.database")
    HealthIndicator databaseHealthIndicator(Spanner spanner, @Value("${payments.spanner.database}") String database) {
        var client = spanner.getDatabaseClient(DatabaseId.of(database));
        return () -> {
            try (var row = client.singleUse().executeQuery(Statement.of("SELECT 1"))) {
                row.next();
                return Health.up().build();
            } catch (SpannerException failure) {
                return Health.down().withDetail("code", failure.getErrorCode()).build();
            }
        };
    }

    @Bean
    @ConditionalOnProperty("payments.formance.url")
    CoreBankingPort formanceLedger(
            @Value("${payments.formance.url}") URI url,
            @Value("${payments.formance.ledger:payments}") String ledgerName,
            @Value("${payments.formance.timeout:5s}") Duration timeout
    ) {
        return new FormanceCoreBanking(url, ledgerName, timeout);
    }
}
