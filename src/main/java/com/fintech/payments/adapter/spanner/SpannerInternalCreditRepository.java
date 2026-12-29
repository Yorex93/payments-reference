package com.fintech.payments.adapter.spanner;

import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Market;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** {@code internal_credits}. Rows are written once. */
final class SpannerInternalCreditRepository extends SpannerVersionedStore<InternalCredit> implements InternalCreditRepository {
    SpannerInternalCreditRepository(SpannerTransactions transactions, EventLog events) {
        super(transactions, events, "internal credit");
    }

    @Override
    Optional<InternalCredit> load(UUID id) {
        return transactions.queryOne(Statement.newBuilder("SELECT * FROM internal_credits WHERE credit_id = @id")
                .bind("id").to(id.toString()).build(), SpannerInternalCreditRepository::credit);
    }

    @Override
    public Optional<InternalCredit> findBySourceTransfer(UUID transferId) {
        return transactions.queryOne(Statement.newBuilder("SELECT * FROM internal_credits WHERE source_transfer_id = @id")
                .bind("id").to(transferId.toString()).build(), SpannerInternalCreditRepository::credit);
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<InternalCredit> action) {
        transactions.eachReadable(Statement.newBuilder("SELECT * FROM internal_credits@{FORCE_INDEX=idx_internal_credits_updated}"
                        + " WHERE update_shard BETWEEN 0 AND 15 AND credited_at >= @since")
                .bind("since").to(Columns.timestamp(since)).build(), SpannerInternalCreditRepository::credit, action);
    }

    @Override
    public void update(Change<InternalCredit> change, long expectedVersion) {
        InternalCreditRepository.super.update(change, expectedVersion);
    }

    @Override
    void write(InternalCredit next, InternalCredit stored) {
        var row = row("internal_credits", stored)
                .set("credit_id").to(next.id().toString())
                .set("source_transfer_id").to(next.sourceTransferId().toString())
                .set("market").to(next.market().name())
                .set("destination_account_ref").to(next.destinationAccountRef())
                .set("credited_at").to(Columns.timestamp(next.creditedAt()));
        Columns.money(row, next.amount());
        transactions.write(row.build());
    }

    private static InternalCredit credit(Struct row) {
        return new InternalCredit(
                Columns.uuid(row, "credit_id"),
                Columns.uuid(row, "source_transfer_id"),
                Columns.money(row),
                Market.valueOf(row.getString("market")),
                row.getString("destination_account_ref"),
                Columns.instant(row, "credited_at")
        );
    }
}
