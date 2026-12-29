package com.fintech.payments.adapter.spanner;

import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.google.cloud.Timestamp;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Struct;
import com.google.cloud.spanner.Value;

import java.time.Instant;
import java.util.UUID;

/** Conversions between column values and ours. */
final class Columns {
    private Columns() {
    }

    static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.ofTimeSecondsAndNanos(instant.getEpochSecond(), instant.getNano());
    }

    static Value json(Object value) {
        return Value.json(StoredJson.write(value));
    }

    static String text(UUID id) {
        return id == null ? null : id.toString();
    }

    static String string(Struct row, String column) {
        return row.isNull(column) ? null : row.getString(column);
    }

    static UUID uuid(Struct row, String column) {
        return row.isNull(column) ? null : UUID.fromString(row.getString(column));
    }

    static Instant instant(Struct row, String column) {
        if (row.isNull(column)) {
            return null;
        }
        var value = row.getTimestamp(column);
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    static <T> T json(Struct row, String column, Class<T> type) {
        return row.isNull(column) ? null : StoredJson.read(row.getJson(column), type);
    }

    static Money money(Struct row) {
        return new Money(row.getLong("amount_minor"), Currency.valueOf(row.getString("currency")));
    }

    static void money(Mutation.WriteBuilder row, Money amount) {
        row.set("amount_minor").to(amount.amountMinor()).set("currency").to(amount.currency().name());
    }

    /** The same columns wherever a row says which command wrote it. */
    static void command(Mutation.WriteBuilder row, CommandContext command) {
        row.set("command_id").to(text(command.commandId()))
                .set("command_name").to(command.name())
                .set("principal_kind").to(command.principal().kind())
                .set("principal_id").to(command.principal().id())
                .set("correlation_id").to(command.correlationId())
                .set("causation_id").to(text(command.causationId()));
    }

    static CommandContext command(Struct row) {
        return new CommandContext(
                uuid(row, "command_id"),
                row.getString("command_name"),
                Principal.of(row.getString("principal_kind"), row.getString("principal_id")),
                row.getString("correlation_id"),
                uuid(row, "causation_id")
        );
    }
}
