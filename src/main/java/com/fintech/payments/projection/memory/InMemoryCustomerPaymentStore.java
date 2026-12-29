package com.fintech.payments.projection.memory;

import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.PaymentFeedCursor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@code customer_payments}. The upsert guard is
 * {@code incoming_version > existing.source_version}: an equal version is a redelivery,
 * and a lower version is a late event. Neither may move the customer row backwards.
 */
public final class InMemoryCustomerPaymentStore implements CustomerPaymentStore, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<CustomerPaymentKey, CustomerPayment> rows = new ConcurrentHashMap<>();

    @Override
    public boolean upsert(CustomerPayment payment) {
        return commits.write(() -> {
            var current = rows.get(payment.key());
            if (current != null && payment.sourceVersion() <= current.sourceVersion()) {
                // Stale or duplicate projection. Keep the newer source version already stored.
                return false;
            }
            rows.put(payment.key(), payment);
            return true;
        });
    }

    @Override
    public Optional<CustomerPayment> find(CustomerPaymentKey key) {
        return commits.read(() -> Optional.ofNullable(rows.get(key)));
    }

    @Override
    public List<CustomerPayment> feed(String customerAccountId, int shardId, PaymentFeedCursor after, int limit) {
        return commits.read(() -> rows.values().stream()
                .filter(payment -> payment.customerAccountId().equals(customerAccountId) && payment.shardId() == shardId)
                .filter(payment -> after == null || after.precedes(payment))
                .sorted(PaymentFeedCursor.NEWEST_FIRST)
                .limit(limit)
                .toList());
    }

    @Override
    public List<CustomerPayment> all() {
        return commits.read(() -> List.copyOf(rows.values()));
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public synchronized Object snapshot() {
        return Map.copyOf(rows);
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized void restore(Object snapshot) {
        rows.clear();
        rows.putAll((Map<CustomerPaymentKey, CustomerPayment>) snapshot);
    }
}
