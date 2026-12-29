package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.JobPositions;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** {@code scheduled_jobs}. */
final class SpannerJobPositions implements JobPositions {
    private final SpannerTransactions transactions;
    private final Clock clock;

    SpannerJobPositions(SpannerTransactions transactions, Clock clock) {
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public Optional<Instant> begin(String job, String owner, Duration lease, Instant first) {
        return transactions.inTransaction(() -> {
            var now = clock.instant();
            var row = transactions.queryOne(Statement.newBuilder("SELECT owner, leased_until, position FROM scheduled_jobs WHERE job = @job")
                    .bind("job").to(job).build(), found -> found);
            var taken = row.filter(found -> !found.isNull("owner") && !found.getString("owner").equals(owner)
                    && Columns.instant(found, "leased_until").isAfter(now));
            if (taken.isPresent()) {
                return Optional.<Instant>empty();
            }
            transactions.write(Mutation.newInsertOrUpdateBuilder("scheduled_jobs")
                    .set("job").to(job).set("owner").to(owner).set("leased_until").to(Columns.timestamp(now.plus(lease))).build());
            return Optional.of(row.map(found -> Columns.instant(found, "position")).orElse(first));
        });
    }

    @Override
    public Optional<Instant> position(String job) {
        return transactions.queryOne(Statement.newBuilder("SELECT position FROM scheduled_jobs WHERE job = @job AND position IS NOT NULL")
                .bind("job").to(job).build(), found -> Columns.instant(found, "position"));
    }

    @Override
    public void done(String job, String owner, Instant position) {
        transactions.inTransaction(() -> transactions.execute(Statement.newBuilder(
                        "UPDATE scheduled_jobs SET owner = NULL, leased_until = NULL, position = @position WHERE job = @job AND owner = @owner")
                .bind("position").to(Columns.timestamp(position)).bind("job").to(job).bind("owner").to(owner).build()));
    }

    @Override
    public void failed(String job, String owner) {
        transactions.inTransaction(() -> transactions.execute(Statement.newBuilder(
                        "UPDATE scheduled_jobs SET owner = NULL, leased_until = NULL WHERE job = @job AND owner = @owner")
                .bind("job").to(job).bind("owner").to(owner).build()));
    }
}
