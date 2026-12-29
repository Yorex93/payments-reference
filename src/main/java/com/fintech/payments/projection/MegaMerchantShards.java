package com.fintech.payments.projection;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Flags high-volume customer accounts and assigns {@code shard_id} 0..15.
 *
 * <p>An ordinary account writes shard 0 and is read with one keyset query. A flagged
 * mega-merchant hashes {@code payment_id} onto sixteen shards so one feed is not a
 * single hotspot. The reader fans in those shards and merges them in Java. Sixteen is
 * a demo fixture, not a capacity limit.
 */
public final class MegaMerchantShards {
    public static final int SHARD_COUNT = 16;
    public static final int MAX_SHARD = SHARD_COUNT - 1;

    private final Set<String> flagged = ConcurrentHashMap.newKeySet();

    public void flag(String customerAccountId) {
        if (customerAccountId == null || customerAccountId.isBlank()) {
            throw new IllegalArgumentException("customer account is required");
        }
        flagged.add(customerAccountId);
    }

    public boolean flagged(String customerAccountId) {
        return flagged.contains(customerAccountId);
    }

    public int shardFor(String customerAccountId, UUID paymentId) {
        if (!flagged(customerAccountId)) {
            return 0;
        }
        return Math.floorMod(paymentId.hashCode(), SHARD_COUNT);
    }
}
