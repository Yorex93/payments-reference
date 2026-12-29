package com.fintech.payments.adapter.spanner;

import com.google.cloud.Timestamp;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.ErrorCode;
import com.google.cloud.spanner.Key;
import com.google.cloud.spanner.KeySet;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.Statement;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Brings a database to the schema this build needs, one numbered file at a time, and refuses to
 * start on an older one. DDL has no transaction, so a migration that was interrupted runs again:
 * what {@link #already} finds done is left out.
 *
 * <p>Instances of the previous release keep running while this happens. A migration may only add;
 * what is no longer used is dropped one release later.
 */
public final class SpannerMigrations {
    private static final String LEDGER = """
            CREATE TABLE IF NOT EXISTS schema_migrations (
                version INT64 NOT NULL,
                name STRING(128) NOT NULL,
                checksum STRING(64) NOT NULL,
                applied_at TIMESTAMP NOT NULL,
            ) PRIMARY KEY (version)""";

    private static final String LOCK = """
            CREATE TABLE IF NOT EXISTS schema_migrations_lock (
                id INT64 NOT NULL,
                owner STRING(36) NOT NULL,
                leased_until TIMESTAMP NOT NULL,
            ) PRIMARY KEY (id)""";
    /** How long a process that died keeps the next one waiting. */
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final int PATIENCE = 60;

    private static final Pattern TABLE = Pattern.compile(
            "(?s)^CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?<name>\\w+)\\s*\\((?<body>.*)\\)\\s*PRIMARY\\s+KEY");
    /** One column per line, name first. */
    private static final Pattern COLUMN = Pattern.compile("(?m)^\\s*([a-z]\\w*)\\s+[A-Z]");
    private static final Pattern COLUMN_CHANGE = Pattern.compile(
            "^ALTER\\s+TABLE\\s+(?<table>\\w+)\\s+(?<action>ADD|DROP)\\s+COLUMN\\s+(?:IF\\s+(?:NOT\\s+)?EXISTS\\s+)?(?<column>\\w+)");

    private static final Pattern CREATED = Pattern.compile(
            "^CREATE\\s+(?:UNIQUE\\s+)?(?:NULL_FILTERED\\s+)?(?<kind>TABLE|INDEX|CHANGE\\s+STREAM)\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?<name>\\w+)");

    private final Spanner spanner;
    private final DatabaseId database;
    private final DatabaseClient client;
    private final List<Migration> migrations;

    public SpannerMigrations(Spanner spanner, DatabaseId database) {
        this(spanner, database, packaged());
    }

    SpannerMigrations(Spanner spanner, DatabaseId database, List<Migration> migrations) {
        this.spanner = spanner;
        this.database = database;
        this.client = spanner.getDatabaseClient(database);
        this.migrations = migrations;
    }

    /**
     * Waits while another process migrates the same database.
     *
     * @return the versions that were applied now
     */
    public List<Integer> migrate() {
        apply(List.of(LEDGER, LOCK));
        var owner = UUID.randomUUID().toString();
        while (!locked(owner)) {
            sleep(Duration.ofSeconds(1));
        }
        // An index on a big table takes longer than any lease that a crash should leave behind.
        var renewal = Thread.ofVirtual().name("migration-lock").start(() -> {
            try {
                while (true) {
                    Thread.sleep(LEASE.dividedBy(3));
                    locked(owner);
                }
            } catch (InterruptedException finished) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            return migrateAlone();
        } finally {
            renewal.interrupt();
            joined(renewal);
            client.readWriteTransaction().run(transaction -> transaction.executeUpdate(Statement.newBuilder(
                    "DELETE FROM schema_migrations_lock WHERE owner = @owner").bind("owner").to(owner).build()));
        }
    }

    private boolean locked(String owner) {
        return Boolean.TRUE.equals(client.readWriteTransaction().run(transaction -> {
            var row = transaction.readRow("schema_migrations_lock", Key.of(1), List.of("owner", "leased_until"));
            var now = Instant.now();
            if (row != null && !row.getString("owner").equals(owner) && Columns.instant(row, "leased_until").isAfter(now)) {
                return false;
            }
            transaction.buffer(Mutation.newInsertOrUpdateBuilder("schema_migrations_lock")
                    .set("id").to(1).set("owner").to(owner).set("leased_until").to(Columns.timestamp(now.plus(LEASE))).build());
            return true;
        }));
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting to change the schema", interrupted);
        }
    }

    private static void joined(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private List<Integer> migrateAlone() {
        var applied = applied();
        requireUnchanged(applied);
        var done = new ArrayList<Integer>();
        for (var migration : migrations) {
            if (!applied.containsKey(migration.version())) {
                apply(migration.statements().stream().filter(statement -> !already(statement)).toList());
                // A table that was there before may be an older one of the same name.
                requireColumns(columns(List.of(migration)));
                record(migration);
                done.add(migration.version());
            }
        }
        return done;
    }

    /** @throws IllegalStateException if this build needs a migration that the database does not have */
    public void requireCurrent() {
        var applied = exists("TABLES", "table_name = 'schema_migrations'") ? applied() : Map.<Integer, String>of();
        requireUnchanged(applied);
        var missing = migrations.stream().map(Migration::version).filter(version -> !applied.containsKey(version)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("the database lacks migrations " + missing + "; run the migrate role first");
        }
        requireColumns(columns(migrations));
        // Not only what was noted: somebody may have dropped an index by hand, and queries name theirs.
        for (var statement : migrations.stream().flatMap(migration -> migration.statements().stream()).toList()) {
            var created = CREATED.matcher(statement);
            if (created.find() && !present(created)) {
                throw new IllegalStateException("the database lacks " + created.group("name") + ", which a migration created");
            }
        }
    }

    private void requireColumns(Set<String> needed) {
        var missing = new TreeSet<>(needed);
        try (var rows = client.singleUse().executeQuery(Statement.of(
                "SELECT table_name, column_name FROM INFORMATION_SCHEMA.COLUMNS WHERE table_schema = ''"))) {
            while (rows.next()) {
                missing.remove(rows.getString(0) + "." + rows.getString(1));
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("the database lacks columns " + missing + "; it was changed by hand, or is older than the first migration");
        }
    }

    /** What these migrations leave behind, as {@code table.column}. */
    static Set<String> columns(List<Migration> migrations) {
        var columns = new TreeSet<String>();
        for (var statement : migrations.stream().flatMap(migration -> migration.statements().stream()).toList()) {
            var table = TABLE.matcher(statement);
            var change = COLUMN_CHANGE.matcher(statement);
            if (table.find()) {
                COLUMN.matcher(table.group("body")).results().forEach(column -> columns.add(table.group("name") + "." + column.group(1)));
            } else if (change.find()) {
                var name = change.group("table") + "." + change.group("column");
                if (change.group("action").equals("ADD")) {
                    columns.add(name);
                } else {
                    columns.remove(name);
                }
            }
        }
        return columns;
    }

    private void requireUnchanged(Map<Integer, String> applied) {
        for (var migration : migrations) {
            var checksum = applied.get(migration.version());
            if (checksum != null && !checksum.equals(migration.checksum())) {
                throw new IllegalStateException("migration " + migration.name() + " was changed after it was applied; add a new one");
            }
        }
    }

    /**
     * Whether an interrupted run, or whoever created the database before there were migrations,
     * has done this already.
     */
    private boolean already(String statement) {
        var created = CREATED.matcher(statement);
        if (created.find()) {
            return present(created);
        }
        var words = statement.split("\\s+");
        return statement.startsWith("ALTER INDEX")
                && exists("INDEX_COLUMNS", "index_name = '" + words[2] + "' AND column_name = '" + words[words.length - 1] + "'");
    }

    private boolean present(Matcher created) {
        var name = "'" + created.group("name") + "'";
        return switch (created.group("kind")) {
            case "TABLE" -> exists("TABLES", "table_name = " + name);
            case "INDEX" -> exists("INDEXES", "index_name = " + name);
            default -> exists("CHANGE_STREAMS", "change_stream_name = " + name);
        };
    }

    /** Change streams have no table_schema column, so this looks at names only; there is one schema. */
    private boolean exists(String view, String condition) {
        try (var rows = client.singleUse().executeQuery(Statement.of(
                "SELECT 1 FROM INFORMATION_SCHEMA." + view + " WHERE " + condition + " LIMIT 1"))) {
            return rows.next();
        }
    }

    private Map<Integer, String> applied() {
        var found = new TreeMap<Integer, String>();
        try (var rows = client.singleUse().read("schema_migrations", KeySet.all(), List.of("version", "checksum"))) {
            while (rows.next()) {
                found.put(Math.toIntExact(rows.getLong("version")), rows.getString("checksum"));
            }
        }
        return found;
    }

    private void record(Migration migration) {
        client.write(List.of(Mutation.newInsertOrUpdateBuilder("schema_migrations")
                .set("version").to(migration.version())
                .set("name").to(migration.name())
                .set("checksum").to(migration.checksum())
                .set("applied_at").to(Timestamp.now())
                .build()));
    }

    private void apply(List<String> statements) {
        if (statements.isEmpty()) {
            return;
        }
        for (var refusals = 1; !submitted(statements); refusals++) {
            if (refusals == PATIENCE) {
                throw new IllegalStateException("another schema change does not end");
            }
            sleep(Duration.ofSeconds(1));
        }
    }

    /** @return false if it was refused, with nothing done, because another change was running; not every server queues them */
    private boolean submitted(List<String> statements) {
        try {
            spanner.getDatabaseAdminClient()
                    .updateDatabaseDdl(database.getInstanceId().getInstance(), database.getDatabase(), statements, null)
                    .get();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while changing the schema", interrupted);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof SpannerException refused && refused.getErrorCode() == ErrorCode.FAILED_PRECONDITION
                    && refused.getMessage().contains("concurrent schema change")) {
                return false;
            }
            throw new IllegalStateException("could not change the schema", failure.getCause());
        }
    }

    /** The files of this build, listed in {@code index.txt} because a jar has no directory to list. */
    static List<Migration> packaged() {
        return resource("index.txt").lines().filter(name -> !name.isBlank()).map(name -> new Migration(name, resource(name))).toList();
    }

    private static String resource(String name) {
        try (InputStream file = SpannerMigrations.class.getResourceAsStream("/db/spanner/" + name)) {
            if (file == null) {
                throw new IllegalStateException("migration " + name + " is not in this build");
            }
            return new String(file.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot read migration " + name, failure);
        }
    }

    /** @param name such as {@code V0002__what_it_does.sql} */
    record Migration(String name, String sql) {
        int version() {
            return Integer.parseInt(name.substring(1, name.indexOf("__")));
        }

        List<String> statements() {
            return Arrays.stream(sql.replaceAll("--[^\n]*", "").split(";")).map(String::strip).filter(ddl -> !ddl.isEmpty()).toList();
        }

        String checksum() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
