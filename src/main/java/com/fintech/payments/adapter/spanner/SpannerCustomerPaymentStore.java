package com.fintech.payments.adapter.spanner;

import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.PaymentFeedCursor;
import com.fintech.payments.shared.Market;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;

import java.util.List;
import java.util.Optional;

/** {@code customer_payments}. */
final class SpannerCustomerPaymentStore implements CustomerPaymentStore {
    private final SpannerTransactions transactions;

    SpannerCustomerPaymentStore(SpannerTransactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public boolean upsert(CustomerPayment payment) {
        return transactions.inTransaction(() -> {
            var newer = transactions.queryOne(Statement.newBuilder(
                            "SELECT 1 FROM customer_payments WHERE payment_id = @id AND leg = @leg AND source_version >= @version")
                    .bind("id").to(payment.paymentId().toString()).bind("leg").to(payment.leg().name())
                    .bind("version").to(payment.sourceVersion()).build(), row -> true);
            if (newer.isPresent()) {
                return false;
            }
            var row = Mutation.newInsertOrUpdateBuilder("customer_payments")
                    .set("payment_id").to(payment.paymentId().toString())
                    .set("leg").to(payment.leg().name())
                    .set("customer_account_id").to(payment.customerAccountId())
                    .set("source").to(payment.source().name())
                    .set("status").to(payment.status().name())
                    .set("market").to(payment.market().name())
                    .set("source_version").to(payment.sourceVersion())
                    .set("shard_id").to(payment.shardId())
                    .set("created_at").to(Columns.timestamp(payment.createdAt()))
                    .set("updated_at").to(Columns.timestamp(payment.updatedAt()));
            Columns.money(row, payment.amount());
            transactions.write(row.build());
            return true;
        });
    }

    @Override
    public Optional<CustomerPayment> find(CustomerPaymentKey key) {
        return transactions.queryOne(Statement.newBuilder("SELECT * FROM customer_payments WHERE payment_id = @id AND leg = @leg")
                .bind("id").to(key.paymentId().toString()).bind("leg").to(key.leg().name()).build(), SpannerCustomerPaymentStore::payment);
    }

    /** Reads one page straight from the index, in its own order. */
    @Override
    public List<CustomerPayment> feed(String customerAccountId, int shardId, PaymentFeedCursor after, int limit) {
        var sql = new StringBuilder("""
                SELECT payment_id, leg, customer_account_id, source, status, amount_minor, currency, market,
                       source_version, shard_id, created_at, updated_at
                FROM customer_payments@{FORCE_INDEX=idx_customer_payments_feed}
                WHERE customer_account_id = @account AND shard_id = @shard
                """);
        if (after != null) {
            sql.append("""
                    AND created_at <= @created AND (created_at < @created
                      OR payment_id < @payment
                      OR (payment_id = @payment AND source < @source)
                      OR (payment_id = @payment AND source = @source AND leg < @leg))
                    """);
        }
        sql.append("ORDER BY created_at DESC, payment_id DESC, source DESC, leg DESC LIMIT @limit");
        var statement = Statement.newBuilder(sql.toString())
                .bind("account").to(customerAccountId).bind("shard").to(shardId).bind("limit").to(limit);
        if (after != null) {
            statement.bind("created").to(Columns.timestamp(after.createdAt()))
                    .bind("payment").to(after.paymentId().toString())
                    .bind("source").to(after.source().name())
                    .bind("leg").to(after.leg().name());
        }
        return transactions.query(statement.build(), SpannerCustomerPaymentStore::payment);
    }

    @Override
    public List<CustomerPayment> all() {
        return transactions.query(Statement.of("SELECT * FROM customer_payments"), SpannerCustomerPaymentStore::payment);
    }

    private static CustomerPayment payment(Struct row) {
        return new CustomerPayment(
                Columns.uuid(row, "payment_id"),
                CustomerPaymentLeg.valueOf(row.getString("leg")),
                row.getString("customer_account_id"),
                CustomerPaymentSource.valueOf(row.getString("source")),
                CustomerPaymentStatus.valueOf(row.getString("status")),
                Columns.money(row),
                Market.valueOf(row.getString("market")),
                row.getLong("source_version"),
                Math.toIntExact(row.getLong("shard_id")),
                Columns.instant(row, "created_at"),
                Columns.instant(row, "updated_at")
        );
    }
}
