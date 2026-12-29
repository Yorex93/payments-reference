package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.EventLog;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.DomainEvent;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Value;

/** {@code domain_events}. The key is the aggregate and its version, so a version can have only one event. */
final class SpannerEventLog implements EventLog {
    private final SpannerTransactions transactions;

    SpannerEventLog(SpannerTransactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public void append(DomainEvent event, CommandContext command) {
        var row = Mutation.newInsertBuilder("domain_events")
                .set("aggregate_id").to(event.aggregateId().toString())
                .set("aggregate_version").to(event.aggregateVersion())
                .set("event_id").to(event.eventId().toString())
                .set("type").to(event.type())
                .set("schema_version").to(StoredJson.SCHEMA_VERSION)
                .set("body").to(Value.json(StoredJson.event(event)))
                .set("occurred_at").to(Columns.timestamp(event.occurredAt()))
                .set("committed_at").to(Value.COMMIT_TIMESTAMP);
        Columns.command(row, command);
        transactions.write(row.build());
    }
}
