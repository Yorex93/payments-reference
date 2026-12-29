package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.PaymentActivity;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.shared.Market;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** {@code payment_activity}, the support view. */
final class SpannerReadModel implements UnifiedReadModelProjection {
    private final SpannerTransactions transactions;

    SpannerReadModel(SpannerTransactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public void upsert(PaymentActivity activity) {
        transactions.inTransaction(() -> {
            if (find(activity.id()).filter(stored -> stored.version() > activity.version()).isPresent()) {
                return;
            }
            var row = Mutation.newInsertOrUpdateBuilder("payment_activity")
                    .set("activity_id").to(activity.id().toString())
                    .set("direction").to(activity.direction())
                    .set("market").to(activity.market().name())
                    .set("state").to(activity.state())
                    .set("version").to(activity.version())
                    .set("updated_at").to(Columns.timestamp(activity.updatedAt()));
            Columns.money(row, activity.amount());
            transactions.write(row.build());
        });
    }

    @Override
    public Optional<PaymentActivity> find(UUID id) {
        return transactions.queryOne(Statement.newBuilder("SELECT * FROM payment_activity WHERE activity_id = @id")
                .bind("id").to(id.toString()).build(), SpannerReadModel::activity);
    }

    @Override
    public List<PaymentActivity> all() {
        return transactions.query(Statement.of("SELECT * FROM payment_activity"), SpannerReadModel::activity);
    }

    private static PaymentActivity activity(Struct row) {
        return new PaymentActivity(
                Columns.uuid(row, "activity_id"),
                row.getString("direction"),
                Market.valueOf(row.getString("market")),
                row.getString("state"),
                Columns.money(row),
                row.getLong("version"),
                Columns.instant(row, "updated_at")
        );
    }
}
