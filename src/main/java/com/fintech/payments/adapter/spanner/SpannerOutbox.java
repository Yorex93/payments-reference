package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.shared.CommandContext;
import com.google.cloud.Timestamp;
import com.google.cloud.spanner.Key;
import com.google.cloud.spanner.KeySet;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;
import com.google.cloud.spanner.Value;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/**
 * {@code outbox} and {@code outbox_partitions}. Rows are keyed by partition and commit time,
 * so reading a partition in order needs no index, and are deleted once delivered. Commits of
 * one payment follow each other, so commit time orders its messages across transactions and
 * {@code sequence} orders them within one.
 */
final class SpannerOutbox implements OutboxPort {
    private static final System.Logger LOG = System.getLogger(SpannerOutbox.class.getName());
    /** A release that can read it will not be there sooner. */
    private static final Duration UNREADABLE_RETRY = Duration.ofMinutes(5);

    private final SpannerTransactions transactions;
    private final Clock clock;

    SpannerOutbox(SpannerTransactions transactions, Clock clock) {
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public void append(OutboxIntent intent, CommandContext command) {
        var stream = intent.stream();
        var row = Mutation.newInsertBuilder("outbox")
                .set("partition_id").to(OutboxPort.partitionOf(stream))
                .set("committed_at").to(Value.COMMIT_TIMESTAMP)
                .set("message_id").to(UUID.randomUUID().toString())
                .set("sequence").to(transactions.nextSequence())
                .set("stream").to(stream)
                .set("intent").to(Columns.json(intent))
                .set("attempts").to(0);
        Columns.command(row, command);
        transactions.write(row.build());
    }

    /**
     * Reads the backlog once. Asking for each message whether its stream waits would take a time that
     * grows with the square of the backlog, and an outage of the ledger would then stop every delivery.
     */
    @Override
    public List<Integer> readyPartitions() {
        return transactions.query(Statement.newBuilder("""
                SELECT DISTINCT partition_id
                FROM (SELECT partition_id FROM outbox
                      GROUP BY partition_id, stream
                      HAVING COUNTIF(retry_at > @now) = 0)
                ORDER BY partition_id
                """).bind("now").to(now()).build(),
                row -> Math.toIntExact(row.getLong("partition_id")));
    }

    @Override
    public boolean lease(int partition, String owner, Duration duration) {
        return transactions.inTransaction(() -> {
            var takenByAnother = transactions.queryOne(Statement.newBuilder(
                            "SELECT 1 FROM outbox_partitions WHERE partition_id = @partition AND owner != @owner AND leased_until > @now")
                    .bind("partition").to(partition).bind("owner").to(owner).bind("now").to(now()).build(), row -> true);
            if (takenByAnother.isPresent()) {
                return false;
            }
            transactions.write(Mutation.newInsertOrUpdateBuilder("outbox_partitions")
                    .set("partition_id").to(partition)
                    .set("owner").to(owner)
                    .set("leased_until").to(Columns.timestamp(clock.instant().plus(duration)))
                    .build());
            return true;
        });
    }

    @Override
    public void release(int partition, String owner) {
        transactions.inTransaction(() -> transactions.execute(Statement.newBuilder(
                        "DELETE FROM outbox_partitions WHERE partition_id = @partition AND owner = @owner")
                .bind("partition").to(partition).bind("owner").to(owner).build()));
    }

    /** A message this release cannot read is postponed like a failed one, and holds up its own stream only. */
    @Override
    public List<OutboxMessage> ready(int partition, int limit) {
        var messages = new ArrayList<OutboxMessage>();
        var waiting = new HashSet<String>();
        for (var row : rows(partition, limit)) {
            if (waiting.contains(row.getString("stream"))) {
                continue;
            }
            try {
                messages.add(message(row));
            } catch (RuntimeException unreadable) {
                waiting.add(row.getString("stream"));
                // The id only: what it says may be about a customer.
                LOG.log(System.Logger.Level.ERROR, () -> "cannot read outbox message " + row.getString("message_id")
                        + "; its payment waits for a release that can: " + unreadable.getClass().getSimpleName());
                postpone(row, clock.instant().plus(UNREADABLE_RETRY));
            }
        }
        return messages;
    }

    /**
     * What follows a waiting message of its stream is skipped here and not by the query. That would look
     * through the partition again for each row, and a long backlog could then never be read.
     */
    private List<Struct> rows(int partition, int limit) {
        var now = now();
        var waiting = new HashSet<String>();
        return transactions.first(limit, Statement.newBuilder("SELECT * FROM outbox WHERE partition_id = @partition ORDER BY committed_at, sequence")
                .bind("partition").to(partition).build(), row -> {
            if (!row.isNull("retry_at") && row.getTimestamp("retry_at").compareTo(now) > 0) {
                waiting.add(row.getString("stream"));
            }
            return !waiting.contains(row.getString("stream"));
        });
    }

    @Override
    public void markPublished(Collection<OutboxMessage> messages) {
        var keys = KeySet.newBuilder();
        messages.forEach(message -> keys.addKey(key(message)));
        transactions.inTransaction(() -> transactions.write(Mutation.delete("outbox", keys.build())));
    }

    @Override
    public void postpone(OutboxMessage message, Instant retryAt) {
        postpone(message.partition(), Columns.timestamp(message.createdAt()), message.id().toString(), retryAt);
    }

    private void postpone(Struct row, Instant retryAt) {
        postpone(row.getLong("partition_id"), row.getTimestamp("committed_at"), row.getString("message_id"), retryAt);
    }

    private void postpone(long partition, Timestamp committed, String id, Instant retryAt) {
        // An update that finds no row does nothing: another worker may have delivered it.
        transactions.inTransaction(() -> transactions.execute(Statement.newBuilder("""
                UPDATE outbox SET attempts = attempts + 1, retry_at = @retry
                WHERE partition_id = @partition AND committed_at = @committed AND message_id = @id
                """).bind("retry").to(Columns.timestamp(retryAt))
                .bind("partition").to(partition)
                .bind("committed").to(committed)
                .bind("id").to(id).build()));
    }

    /** A message that this release cannot read may be among them. Then only its type is known. */
    @Override
    public List<Failing> failing(int limit) {
        return transactions.query(Statement.newBuilder("""
                SELECT message_id, stream, intent, JSON_VALUE(intent, '$.type') AS what, attempts, committed_at FROM outbox
                WHERE attempts >= @failing ORDER BY STARTS_WITH(stream, @money) DESC, committed_at LIMIT @limit
                """).bind("failing").to(FAILING_AFTER).bind("money").to(OutboxIntent.MONEY).bind("limit").to(limit).build(), row -> new Failing(
                Columns.uuid(row, "message_id"), row.getString("stream"), Columns.string(row, "what"),
                Math.toIntExact(row.getLong("attempts")), Columns.instant(row, "committed_at"), posting(row)));
    }

    private static LedgerPosting posting(Struct row) {
        try {
            return Columns.json(row, "intent", OutboxIntent.class).posting();
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    @Override
    public boolean setAside(UUID id, String actor, String note) {
        return transactions.inTransaction(() -> {
            var kept = transactions.execute(Statement.newBuilder("""
                    INSERT INTO outbox_set_aside (message_id, stream, intent, committed_at, set_aside_at, set_aside_by, note)
                    SELECT message_id, stream, intent, committed_at, @now, @actor, @note FROM outbox
                    WHERE message_id = @id AND attempts >= @failing
                    """).bind("id").to(id.toString()).bind("failing").to(FAILING_AFTER)
                    .bind("now").to(now()).bind("actor").to(actor).bind("note").to(note).build());
            if (kept == 1) {
                transactions.execute(Statement.newBuilder("DELETE FROM outbox WHERE message_id = @id").bind("id").to(id.toString()).build());
            }
            return kept == 1;
        });
    }

    @Override
    public Backlog backlog() {
        return transactions.queryOne(Statement.newBuilder("""
                SELECT COUNT(*) AS messages,
                       MIN(IF(STARTS_WITH(stream, @money), committed_at, NULL)) AS money,
                       MIN(IF(STARTS_WITH(stream, @money), NULL, committed_at)) AS other
                FROM outbox
                """).bind("money").to(OutboxIntent.MONEY).build(),
                row -> new Backlog(row.getLong("messages"), age(row, "money"), age(row, "other"))).orElseThrow();
    }

    private Duration age(Struct row, String column) {
        var oldest = Columns.instant(row, column);
        return oldest == null ? Duration.ZERO : Duration.between(oldest, clock.instant());
    }

    private Timestamp now() {
        return Columns.timestamp(clock.instant());
    }

    private static Key key(OutboxMessage message) {
        return Key.of(message.partition(), Columns.timestamp(message.createdAt()), message.id().toString());
    }

    private static OutboxMessage message(Struct row) {
        return new OutboxMessage(
                Columns.uuid(row, "message_id"),
                Math.toIntExact(row.getLong("partition_id")),
                row.getString("stream"),
                Columns.json(row, "intent", OutboxIntent.class),
                Columns.command(row),
                Columns.instant(row, "committed_at"),
                Math.toIntExact(row.getLong("attempts")),
                false
        );
    }
}
