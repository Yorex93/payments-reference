package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.TransactionalResource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * In-process {@link TransactionRunner}. A top-level call snapshots every registered
 * store, runs the work, and restores those snapshots if the work throws. Nested calls
 * join the outer scope so a use case can call another write helper without opening a
 * second commit. Provider, screening, and ledger drain stay outside this type.
 */
public final class InMemoryTransactionRunner implements TransactionRunner {
    private final List<TransactionalResource> resources;
    private final CommitLock lock = new CommitLock();
    private final ThreadLocal<Integer> depth = ThreadLocal.withInitial(() -> 0);
    private final AtomicInteger invocations = new AtomicInteger();
    private final AtomicInteger commits = new AtomicInteger();
    private final AtomicInteger rollbacks = new AtomicInteger();

    public InMemoryTransactionRunner(TransactionalResource... resources) {
        this.resources = List.of(resources);
        this.resources.forEach(resource -> resource.shareLock(lock));
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return lock.write(() -> commit(work));
    }

    private <T> T commit(Supplier<T> work) {
        if (depth.get() > 0) {
            depth.set(depth.get() + 1);
            try {
                return work.get();
            } finally {
                depth.set(depth.get() - 1);
            }
        }
        invocations.incrementAndGet();
        var snapshots = new ArrayList<Object>(resources.size());
        for (var resource : resources) {
            snapshots.add(resource.snapshot());
        }
        depth.set(1);
        try {
            var result = work.get();
            commits.incrementAndGet();
            return result;
        } catch (RuntimeException | Error failure) {
            for (var index = 0; index < resources.size(); index++) {
                resources.get(index).restore(snapshots.get(index));
            }
            rollbacks.incrementAndGet();
            throw failure;
        } finally {
            depth.set(0);
        }
    }

    public boolean inTransaction() {
        return depth.get() > 0;
    }

    public int invocations() {
        return invocations.get();
    }

    public int commits() {
        return commits.get();
    }

    public int rollbacks() {
        return rollbacks.get();
    }
}
