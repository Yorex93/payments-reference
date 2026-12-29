package com.fintech.payments.outbound.store;

import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.ports.VersionedStore;

import java.util.Optional;
import java.util.UUID;

/**
 * Store for quotes. Intents are not idempotency-keyed: each prepare is a new quote. The
 * version check on {@code update} is what stops one quote from funding two transfers.
 */
public interface PaymentIntentRepository extends VersionedStore<PaymentIntent> {
    Optional<PaymentIntent> find(UUID id);
}
