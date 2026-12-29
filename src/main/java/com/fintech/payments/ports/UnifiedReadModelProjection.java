package com.fintech.payments.ports;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read model written only from the outbox. Query paths read this, not the aggregates,
 * so a support screen cannot accidentally drive a state transition.
 */
public interface UnifiedReadModelProjection {
    void upsert(PaymentActivity activity);

    Optional<PaymentActivity> find(UUID id);

    List<PaymentActivity> all();
}
