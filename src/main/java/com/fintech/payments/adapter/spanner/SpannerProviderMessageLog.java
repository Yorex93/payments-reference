package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.ProviderMessageLog;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Value;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** {@code provider_messages}. Written on its own: the message is kept even when handling it fails. */
final class SpannerProviderMessageLog implements ProviderMessageLog {
    private final DatabaseClient database;
    private final Clock clock;

    SpannerProviderMessageLog(DatabaseClient database, Clock clock) {
        this.database = database;
        this.clock = clock;
    }

    @Override
    public void received(Message message) {
        database.write(List.of(Mutation.newInsertOrUpdateBuilder("provider_messages")
                .set("message_id").to(message.id().toString())
                .set("path").to(message.path())
                .set("body").to(message.body())
                .set("correlation_id").to(message.correlationId())
                .set("received_at").to(Value.COMMIT_TIMESTAMP)
                .build()));
    }

    @Override
    public void refused(UUID id, int status) {
        database.write(List.of(Mutation.newUpdateBuilder("provider_messages")
                .set("message_id").to(id.toString())
                .set("refused_status").to(status)
                .set("refused_at").to(Columns.timestamp(clock.instant()))
                .build()));
    }

    @Override
    public List<Refused> refused(int limit) {
        var refused = new ArrayList<Refused>();
        try (var row = database.singleUse().executeQuery(Statement.newBuilder("""
                SELECT message_id, path, body, correlation_id, refused_status, refused_at
                FROM provider_messages@{FORCE_INDEX=idx_provider_messages_refused, spanner_emulator.disable_query_null_filtered_index_check=true}
                WHERE refused_at IS NOT NULL ORDER BY refused_at LIMIT @limit""").bind("limit").to(limit).build())) {
            while (row.next()) {
                refused.add(new Refused(
                        new Message(UUID.fromString(row.getString("message_id")), row.getString("path"), row.getString("body"),
                                row.getString("correlation_id")),
                        (int) row.getLong("refused_status"),
                        Columns.instant(row.getCurrentRowAsStruct(), "refused_at")));
            }
        }
        return List.copyOf(refused);
    }

    @Override
    public long countRefused() {
        try (var row = database.singleUse().executeQuery(Statement.of("""
                SELECT COUNT(*) FROM provider_messages@{FORCE_INDEX=idx_provider_messages_refused, spanner_emulator.disable_query_null_filtered_index_check=true} WHERE refused_at IS NOT NULL"""))) {
            row.next();
            return row.getLong(0);
        }
    }

    @Override
    public boolean handled(UUID id, String actor, String note) {
        return database.readWriteTransaction().run(transaction -> transaction.executeUpdate(Statement.newBuilder("""
                UPDATE provider_messages SET refused_at = NULL, handled_by = @actor, handled_note = @note
                WHERE message_id = @id AND refused_at IS NOT NULL""")
                .bind("id").to(id.toString()).bind("actor").to(actor).bind("note").to(note).build())) == 1;
    }
}
