package com.fintech.payments.adapter.spanner;

import java.util.function.Consumer;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.CommitUnknownException;
import com.fintech.payments.shared.DuplicateKeyException;
import com.fintech.payments.shared.UnreadableRowsException;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.ErrorCode;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.ReadContext;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;
import com.google.cloud.spanner.TransactionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Read-write transactions. Work inside one shares its {@link TransactionContext}, and a
 * nested call joins it. Spanner may abort a transaction and run the work again, so the work
 * must touch nothing but the database; {@code Commands} already guarantees that.
 *
 * <p>Writes are buffered and applied at commit, so a read inside the transaction does not
 * see them.
 */
final class SpannerTransactions implements TransactionRunner {
    private static final int KEYS_AT_ONCE = 500;

    private final ScopedValue<Open> current = ScopedValue.newInstance();
    private final DatabaseClient database;

    SpannerTransactions(DatabaseClient database) {
        this.database = database;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        if (current.isBound()) {
            return work.get();
        }
        var progress = new Progress();
        try {
            return database.readWriteTransaction().run(transaction -> {
                progress.committing = false;
                progress.refused = null;
                try {
                    var result = ScopedValue.where(current, new Open(transaction)).call(work::get);
                    progress.committing = true;
                    return result;
                } catch (SpannerException failure) {
                    throw failure; // the client retries an abort
                } catch (RuntimeException failure) {
                    progress.refused = failure; // the client would wrap it
                    throw failure;
                }
            });
        } catch (SpannerException failure) {
            throw progress.refused != null ? progress.refused : translate(failure, progress.committing);
        }
    }

    private static RuntimeException translate(SpannerException failure, boolean committing) {
        if (failure.getErrorCode() == ErrorCode.ALREADY_EXISTS) {
            return new DuplicateKeyException("a unique key was taken by another transaction");
        }
        if (!committing) {
            return failure; // nothing was sent to commit
        }
        return switch (failure.getErrorCode()) {
            case DEADLINE_EXCEEDED, UNAVAILABLE, UNKNOWN, INTERNAL, CANCELLED ->
                    new CommitUnknownException("Spanner did not confirm the commit", failure);
            default -> failure;
        };
    }

    void write(Mutation mutation) {
        open().transaction.buffer(mutation);
    }

    long execute(Statement statement) {
        return open().transaction.executeUpdate(statement);
    }

    /** Numbers the outbox rows of one transaction, which all get the same commit timestamp. */
    long nextSequence() {
        return open().sequence++;
    }

    /** Reads inside the running transaction, or else the latest committed data. */
    <T> List<T> query(Statement statement, Function<Struct, T> mapper) {
        var rows = new ArrayList<T>();
        each(statement, mapper, rows::add);
        return rows;
    }

    /** Hands over rows as they arrive, so memory does not grow with the result. */
    <T> void each(Statement statement, Function<Struct, T> mapper, Consumer<T> action) {
        try (var results = reads().executeQuery(statement)) {
            while (results.next()) {
                action.accept(mapper.apply(results.getCurrentRowAsStruct()));
            }
        }
    }

    /**
     * As {@link #each}, for jobs that look after many payments: a row that this release cannot read
     * does not keep the others from them. It fails at the end, because the job is not done.
     *
     * @throws UnreadableRowsException after the last row
     */
    <T> void eachReadable(Statement statement, Function<Struct, T> mapper, Consumer<T> action) {
        var unreadable = new ArrayList<RuntimeException>();
        each(statement, row -> {
            try {
                return Optional.of(mapper.apply(row));
            } catch (RuntimeException failure) {
                unreadable.add(failure);
                return Optional.<T>empty();
            }
        }, read -> read.ifPresent(action));
        if (!unreadable.isEmpty()) {
            throw new UnreadableRowsException(unreadable.size(), unreadable.getFirst());
        }
    }

    /**
     * Finds ids with one query and loads their rows by key, some hundred at a time. As one query with
     * {@code IN (SELECT ...)} it can compare every row of the table with every id.
     *
     * @param ids  gives the id first
     * @param rows has to check again what {@code ids} asked for: a row may have changed in between
     */
    <T> void eachByKey(Statement ids, Function<List<String>, Statement> rows, Function<Struct, T> mapper, Consumer<T> action) {
        var batch = new ArrayList<String>();
        each(ids, row -> row.getString(0), id -> {
            batch.add(id);
            if (batch.size() == KEYS_AT_ONCE) {
                each(rows.apply(batch), mapper, action);
                batch.clear();
            }
        });
        if (!batch.isEmpty()) {
            each(rows.apply(batch), mapper, action);
        }
    }

    /** The same for ids that are known already. */
    <T> void byKey(List<String> ids, Function<List<String>, Statement> rows, Function<Struct, T> mapper, Consumer<T> action) {
        for (var from = 0; from < ids.size(); from += KEYS_AT_ONCE) {
            each(rows.apply(ids.subList(from, Math.min(ids.size(), from + KEYS_AT_ONCE))), mapper, action);
        }
    }

    /** The first rows that match, in the order of the statement. Reads no further than it has to. */
    List<Struct> first(int limit, Statement statement, Predicate<Struct> matches) {
        var rows = new ArrayList<Struct>();
        try (var results = reads().executeQuery(statement)) {
            while (rows.size() < limit && results.next()) {
                var row = results.getCurrentRowAsStruct();
                if (matches.test(row)) {
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    <T> Optional<T> queryOne(Statement statement, Function<Struct, T> mapper) {
        return query(statement, mapper).stream().findFirst();
    }

    private ReadContext reads() {
        return current.isBound() ? current.get().transaction : database.singleUse();
    }

    private Open open() {
        if (!current.isBound()) {
            throw new IllegalStateException("a write needs a transaction");
        }
        return current.get();
    }

    private static final class Open {
        private final TransactionContext transaction;
        private long sequence;

        private Open(TransactionContext transaction) {
            this.transaction = transaction;
        }
    }

    private static final class Progress {
        private boolean committing;
        private RuntimeException refused;
    }
}
