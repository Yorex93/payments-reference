package com.fintech.payments.adapter.spanner;

import com.fintech.payments.SpannerContainer;
import com.fintech.payments.shared.Limits;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.Statement;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A release meets databases of every age. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerMigrationsTest {
    private static final List<SpannerMigrations.Migration> ALL = SpannerMigrations.packaged();

    private final DatabaseId database = SpannerContainer.emptyDatabase();
    private final Spanner spanner = SpannerContainer.spanner();
    private final SpannerMigrations migrations = new SpannerMigrations(spanner, database);

    @Test
    void anEmptyDatabaseGetsEverythingOnce() {
        assertThrows(IllegalStateException.class, migrations::requireCurrent);

        assertEquals(versions(ALL), migrations.migrate());

        assertDoesNotThrow(migrations::requireCurrent);
        assertEquals(List.of(), migrations.migrate());
    }

    @Test
    void aDatabaseFromBeforeMigrationsIsTakenOver() throws Exception {
        spanner.getDatabaseAdminClient().updateDatabaseDdl(
                database.getInstanceId().getInstance(), database.getDatabase(), ALL.getFirst().statements(), null).get();

        assertEquals(versions(ALL), migrations.migrate());
        assertDoesNotThrow(migrations::requireCurrent);
    }

    /** Creating a database takes minutes, and a table alone does not mean that the rest is there. */
    @Test
    void aHalfCreatedDatabaseIsCompleted() throws Exception {
        var half = ALL.getFirst().statements().subList(0, ALL.getFirst().statements().size() / 2);
        spanner.getDatabaseAdminClient().updateDatabaseDdl(
                database.getInstanceId().getInstance(), database.getDatabase(), half, null).get();

        migrations.migrate();

        assertDoesNotThrow(migrations::requireCurrent);
    }

    @Test
    void anIndexThatSomebodyDroppedStopsTheStart() throws Exception {
        migrations.migrate();
        spanner.getDatabaseAdminClient().updateDatabaseDdl(database.getInstanceId().getInstance(), database.getDatabase(),
                List.of("DROP INDEX " + ALL.getFirst().sql().replaceAll("(?s).*?CREATE (?:NULL_FILTERED )?INDEX (?:IF NOT EXISTS )?(\\w+).*", "$1")), null).get();

        assertThrows(IllegalStateException.class, migrations::requireCurrent);
    }

    @Test
    void aColumnThatSomebodyDroppedStopsTheStart() throws Exception {
        migrations.migrate();
        change("ALTER TABLE provider_messages DROP COLUMN handled_note");

        var refusal = assertThrows(IllegalStateException.class, migrations::requireCurrent);
        assertTrue(refusal.getMessage().contains("provider_messages.handled_note"), refusal.getMessage());
    }

    /** A table of the same name is not the same table. Noting the baseline as done would hide that. */
    @Test
    void aDatabaseOlderThanTheBaselineIsNotTakenOver() throws Exception {
        var older = ALL.getFirst().statements().stream()
                .map(ddl -> ddl.replaceAll("(?m)^\\s*retry_at TIMESTAMP,?\\s*$", "")).toArray(String[]::new);
        change(older);

        var refusal = assertThrows(IllegalStateException.class, migrations::migrate);
        assertTrue(refusal.getMessage().contains("retry_at"), refusal.getMessage());
        assertThrows(IllegalStateException.class, migrations::requireCurrent);
    }

    /** Two deployments start at once, or somebody runs the job by hand. */
    @Test
    void twoMigrationsAtOnceBothSucceed() throws Exception {
        try (var both = Executors.newFixedThreadPool(2)) {
            for (var run : both.invokeAll(List.<Callable<List<Integer>>>of(
                    migrations::migrate, new SpannerMigrations(spanner, database)::migrate))) {
                run.get();
            }
        }
        assertDoesNotThrow(migrations::requireCurrent);
    }

    private void change(String... ddl) throws Exception {
        spanner.getDatabaseAdminClient().updateDatabaseDdl(
                database.getInstanceId().getInstance(), database.getDatabase(), List.of(ddl), null).get();
    }

    @Test
    void anInterruptedMigrationCanRunAgain() {
        migrations.migrate();
        // As if the process had died after the schema changed and before that was noted.
        spanner.getDatabaseClient(database).readWriteTransaction().run(transaction ->
                transaction.executeUpdate(Statement.of("DELETE FROM schema_migrations WHERE version > 1")));

        assertEquals(versions(ALL.subList(1, ALL.size())), migrations.migrate());
    }

    @Test
    void anAppliedMigrationMayNotChange() {
        migrations.migrate();
        var edited = List.of(new SpannerMigrations.Migration(ALL.getFirst().name(), ALL.getFirst().sql() + "-- edited"));

        assertThrows(IllegalStateException.class, () -> new SpannerMigrations(spanner, database, edited).requireCurrent());
    }

    /** If the domain allowed more than a column holds, saving would fail for good, with money waiting. */
    @Test
    void theDomainsLimitsAreTheColumnsLimits() {
        migrations.migrate();
        var expected = new TreeMap<>(Map.of(
                "transfers.caller_id", Limits.IDENTIFIER, "transfers.idempotency_key", Limits.IDENTIFIER,
                "transfers.source_account_id", Limits.IDENTIFIER, "transfers.failure_reason", Limits.REASON,
                "transfer_attempts.provider_ref", Limits.IDENTIFIER, "incoming_credits.provider_ref", Limits.IDENTIFIER,
                "incoming_credits.destination_account_ref", Limits.IDENTIFIER, "credit_returns.reason", Limits.REASON,
                "credit_returns.provider_ref", Limits.IDENTIFIER, "domain_events.principal_id", Limits.IDENTIFIER));
        expected.put("domain_events.correlation_id", Limits.IDENTIFIER);
        expected.put("transfers.channel", Limits.CHANNEL);
        expected.put("incoming_credits.method", Limits.CODE);
        expected.put("incoming_credits.provider", Limits.CODE);

        var actual = new TreeMap<String, Integer>();
        try (var rows = spanner.getDatabaseClient(database).singleUse().executeQuery(Statement.of(
                "SELECT table_name || '.' || column_name AS name, spanner_type FROM INFORMATION_SCHEMA.COLUMNS WHERE table_schema = ''"))) {
            while (rows.next()) {
                if (expected.containsKey(rows.getString("name"))) {
                    actual.put(rows.getString("name"), Integer.valueOf(rows.getString("spanner_type").replaceAll("\\D", "")));
                }
            }
        }
        assertEquals(expected, actual);
    }

    private static List<Integer> versions(List<SpannerMigrations.Migration> migrations) {
        return migrations.stream().map(SpannerMigrations.Migration::version).toList();
    }
}
