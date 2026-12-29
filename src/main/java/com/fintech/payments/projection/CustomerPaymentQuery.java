package com.fintech.payments.projection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Customer feed reader. Pages are keyset-only: the cursor is the last
 * {@code (created_at, payment_id, source, leg)} and the store is asked for
 * {@code pageSize + 1} rows so {@code hasMore} does not need a count query.
 *
 * <p>A flagged mega-merchant is read as sixteen shard queries and merged here.
 */
public final class CustomerPaymentQuery {
    private final CustomerPaymentStore hot;
    private final MegaMerchantShards shards;

    public CustomerPaymentQuery(
            CustomerPaymentStore hot,
            MegaMerchantShards shards
    ) {
        this.hot = hot;
        this.shards = shards;
    }

    public PaymentFeedPage page(String customerAccountId, String cursor, int pageSize) {
        if (customerAccountId == null || customerAccountId.isBlank()) {
            throw new IllegalArgumentException("customer account is required");
        }
        if (pageSize < 1) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        var decoded = cursor == null || cursor.isBlank() ? null : PaymentFeedCursor.decode(cursor);
        var merged = mergedFeed(customerAccountId, decoded, pageSize + 1);
        var afterCursor = new ArrayList<CustomerPayment>();
        for (var payment : merged) {
            if (decoded == null || decoded.precedes(payment)) {
                afterCursor.add(payment);
            }
        }
        // Lookahead: fetch one extra row to learn hasMore without OFFSET or COUNT.
        var window = afterCursor.subList(0, Math.min(afterCursor.size(), pageSize + 1));
        var hasMore = window.size() > pageSize;
        var items = hasMore ? List.copyOf(window.subList(0, pageSize)) : List.copyOf(window);
        var next = hasMore ? PaymentFeedCursor.from(items.getLast()).encode() : null;
        return new PaymentFeedPage(items, next, hasMore);
    }

    private List<CustomerPayment> mergedFeed(String customerAccountId, PaymentFeedCursor cursor, int limit) {
        var byKey = new LinkedHashMap<CustomerPaymentKey, CustomerPayment>();
        for (var payment : hotRows(customerAccountId, cursor, limit)) {
            putNewer(byKey, payment);
        }
        var rows = new ArrayList<>(byKey.values());
        rows.sort(PaymentFeedCursor.NEWEST_FIRST);
        return rows;
    }

    private List<CustomerPayment> hotRows(String customerAccountId, PaymentFeedCursor cursor, int limit) {
        if (!shards.flagged(customerAccountId)) {
            return hot.feed(customerAccountId, 0, cursor, limit);
        }
        // k-way fan-in: each shard is an independent keyset, merged in Java.
        var rows = new ArrayList<CustomerPayment>();
        for (var shard = 0; shard < MegaMerchantShards.SHARD_COUNT; shard++) {
            rows.addAll(hot.feed(customerAccountId, shard, cursor, limit));
        }
        return rows;
    }

    private static void putNewer(Map<CustomerPaymentKey, CustomerPayment> byKey, CustomerPayment payment) {
        var current = byKey.get(payment.key());
        if (current == null || payment.sourceVersion() > current.sourceVersion()) {
            byKey.put(payment.key(), payment);
        }
    }
}
