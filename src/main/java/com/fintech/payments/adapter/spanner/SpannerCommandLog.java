package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.shared.CommandContext;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Value;

import java.util.UUID;

/** {@code command_log}. */
final class SpannerCommandLog implements CommandLog {
    private final SpannerTransactions transactions;

    SpannerCommandLog(SpannerTransactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public void record(CommandContext command) {
        var row = Mutation.newInsertBuilder("command_log").set("committed_at").to(Value.COMMIT_TIMESTAMP);
        Columns.command(row, command);
        transactions.write(row.build());
    }

    @Override
    public boolean committed(UUID commandId) {
        return transactions.queryOne(
                Statement.newBuilder("SELECT 1 FROM command_log WHERE command_id = @id").bind("id").to(commandId.toString()).build(),
                row -> true
        ).orElse(false);
    }
}
