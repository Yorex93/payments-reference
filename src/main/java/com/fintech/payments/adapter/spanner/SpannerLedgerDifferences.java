package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.LedgerDifferences;
import com.google.cloud.spanner.Statement;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** {@code ledger_differences}. */
final class SpannerLedgerDifferences implements LedgerDifferences {
    private static final String OPEN =
            "ledger_differences@{FORCE_INDEX=idx_ledger_differences_open, spanner_emulator.disable_query_null_filtered_index_check=true}"
                    + " WHERE open_since IS NOT NULL";

    /** The explanation is over, but who gave it stays readable. */
    private static final String EXPLANATION_ENDS =
            "settled_note = IF(settled_by IS NULL, settled_note, SUBSTR(CONCAT(settled_by, ': ', settled_note), 1, 256)), settled_by = NULL";

    private final SpannerTransactions transactions;
    private final Clock clock;

    SpannerLedgerDifferences(SpannerTransactions transactions, Clock clock) {
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public void found(UUID paymentId, Kind kind, String what) {
        // One that agreed again and now differs once more is opened again. One that staff explained is not.
        transactions.inTransaction(() -> {
            var updated = transactions.execute(Statement.newBuilder("""
                    UPDATE ledger_differences SET open_since = COALESCE(open_since, @now), what = @what
                    WHERE payment_id = @id AND (open_since IS NOT NULL OR settled_by IS NULL)""")
                    .bind("now").to(Columns.timestamp(clock.instant())).bind("what").to(what).bind("id").to(paymentId.toString()).build());
            if (updated == 0) {
                transactions.execute(Statement.newBuilder("""
                        INSERT OR IGNORE INTO ledger_differences (payment_id, kind, what, found_at, open_since)
                        VALUES (@id, @kind, @what, @now, @now)""")
                        .bind("id").to(paymentId.toString()).bind("kind").to(kind.name()).bind("what").to(what)
                        .bind("now").to(Columns.timestamp(clock.instant())).build());
            }
        });
    }

    @Override
    public boolean reopen(UUID paymentId, String what) {
        return transactions.inTransaction(() -> transactions.execute(Statement.newBuilder(
                        "UPDATE ledger_differences SET open_since = @now, what = @what, " + EXPLANATION_ENDS
                                + " WHERE payment_id = @id AND open_since IS NULL AND settled_by IS NOT NULL AND what != @what")
                .bind("now").to(Columns.timestamp(clock.instant())).bind("what").to(what).bind("id").to(paymentId.toString()).build())) == 1;
    }

    @Override
    public void gone(UUID paymentId) {
        transactions.inTransaction(() -> transactions.execute(Statement.newBuilder(
                "UPDATE ledger_differences SET open_since = NULL, " + EXPLANATION_ENDS + " WHERE payment_id = @id").bind("id").to(paymentId.toString()).build()));
    }

    @Override
    public List<Difference> open(int limit) {
        return transactions.query(Statement.newBuilder("SELECT payment_id, kind, what, open_since FROM " + OPEN + " ORDER BY open_since LIMIT @limit")
                .bind("limit").to(limit).build(), row -> new Difference(
                        Columns.uuid(row, "payment_id"), Kind.valueOf(row.getString("kind")), row.getString("what"), Columns.instant(row, "open_since")));
    }

    @Override
    public long count() {
        return transactions.queryOne(Statement.of("SELECT COUNT(*) AS open FROM " + OPEN), row -> row.getLong("open")).orElseThrow();
    }

    @Override
    public boolean settle(UUID paymentId, String read, String actor, String note) {
        return transactions.inTransaction(() -> {
            var open = transactions.queryOne(Statement.newBuilder(
                            "SELECT what FROM ledger_differences WHERE payment_id = @id AND open_since IS NOT NULL")
                    .bind("id").to(paymentId.toString()).build(), row -> row.getString("what"));
            if (open.isEmpty()) {
                return false;
            }
            if (!open.get().equals(read)) {
                throw new ChangedSinceReadException(paymentId);
            }
            transactions.execute(Statement.newBuilder("""
                    UPDATE ledger_differences SET open_since = NULL, settled_by = @actor, settled_note = @note
                    WHERE payment_id = @id""")
                    .bind("id").to(paymentId.toString()).bind("actor").to(actor).bind("note").to(note).build());
            return true;
        });
    }
}
