package com.fintech.payments.projection;

import java.util.List;
import java.util.Optional;

/**
 * Hot store for {@code customer_payments}. {@link #upsert} is version-guarded and
 * returns whether the row changed. {@link #feed} returns one page
 * of one shard, so neither a long history nor a mega-merchant is read as a whole.
 */
public interface CustomerPaymentStore {
    boolean upsert(CustomerPayment payment);

    Optional<CustomerPayment> find(CustomerPaymentKey key);

    /** @param after continue after this row, or null for the first page. Newest first. */
    List<CustomerPayment> feed(String customerAccountId, int shardId, PaymentFeedCursor after, int limit);

    List<CustomerPayment> all();
}
