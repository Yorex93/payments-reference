package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.PaymentActivity;
import com.fintech.payments.ports.UnifiedReadModelProjection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Read model double. A late event with an older aggregate version is dropped so a
 * reordered outbox cannot move the support view backwards.
 */
public final class InMemoryReadModel implements UnifiedReadModelProjection {
    private final Map<UUID, PaymentActivity> rows = new LinkedHashMap<>();

    @Override
    public synchronized void upsert(PaymentActivity activity) {
        var current = rows.get(activity.id());
        if (current != null && current.version() > activity.version()) {
            // Stale projection. Keep the newer aggregate version already stored.
            return;
        }
        rows.put(activity.id(), activity);
    }

    @Override
    public synchronized Optional<PaymentActivity> find(UUID id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public synchronized List<PaymentActivity> all() {
        return List.copyOf(new ArrayList<>(rows.values()));
    }
}
