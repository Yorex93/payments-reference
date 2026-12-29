package com.fintech.payments.projection;

import com.fintech.payments.ports.CustomerPaymentSnapshot;

/**
 * Idempotent writer of {@code customer_payments}. Live outbox delivery and drift repair
 * both call this type, so a repair cannot invent a second mapping.
 *
 * <p>The store applies a row only when {@code incoming_version > existing.source_version}.
 * A redelivery of the same version is a no-op. Status mapping happens here, before the
 * write, so {@code UNKNOWN} cannot be persisted on the customer row.
 */
public final class CustomerPaymentProjector {
    private final CustomerPaymentStore store;
    private final MegaMerchantShards shards;

    public CustomerPaymentProjector(CustomerPaymentStore store, MegaMerchantShards shards) {
        this.store = store;
        this.shards = shards;
    }

    public boolean project(CustomerPaymentSnapshot snapshot) {
        var source = CustomerPaymentSource.valueOf(snapshot.source());
        var payment = new CustomerPayment(
                snapshot.paymentId(),
                CustomerPaymentLeg.valueOf(snapshot.leg()),
                snapshot.customerAccountId(),
                source,
                CustomerStatusMapper.customerStatus(source, snapshot.internalState()),
                snapshot.amount(),
                snapshot.market(),
                snapshot.sourceVersion(),
                shards.shardFor(snapshot.customerAccountId(), snapshot.paymentId()),
                snapshot.createdAt(),
                snapshot.updatedAt()
        );
        return store.upsert(payment);
    }
}
