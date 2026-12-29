package com.fintech.payments.ports.memory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Restores an in-memory table without ever emptying it. Readers do not take the
 * transaction lock, so clearing first would make committed rows vanish for a moment.
 */
public final class Rollback {
    private Rollback() {
    }

    public static <K, V> void restore(ConcurrentHashMap<K, V> table, Map<K, V> saved) {
        table.putAll(saved);
        table.keySet().retainAll(saved.keySet());
    }
}
