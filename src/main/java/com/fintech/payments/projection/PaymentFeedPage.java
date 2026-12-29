package com.fintech.payments.projection;

import java.util.List;

/**
 * One keyset page. {@code hasMore} is true when the store returned {@code pageSize + 1}
 * rows; the extra row is lookahead and is not included in {@code items}.
 * {@code nextCursor} is the opaque encoding of the last returned item.
 */
public record PaymentFeedPage(List<CustomerPayment> items, String nextCursor, boolean hasMore) {
    public PaymentFeedPage {
        items = List.copyOf(items);
        if (hasMore && (nextCursor == null || nextCursor.isBlank())) {
            throw new IllegalArgumentException("a page with more rows must carry a cursor");
        }
    }
}
