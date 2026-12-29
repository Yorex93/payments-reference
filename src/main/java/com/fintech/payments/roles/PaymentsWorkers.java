package com.fintech.payments.roles;

import com.fintech.payments.runtime.OutboxRelay;
import com.fintech.payments.ports.OutboxPort;

/**
 * {@code payments-workers}: delivers the outbox to the ledger, the read models, and the
 * terminals. Run several; they share the partitions between them.
 */
public final class PaymentsWorkers implements AutoCloseable {
    private final OutboxPort outbox;
    private final OutboxRelay relay;

    public PaymentsWorkers(OutboxPort outbox, OutboxRelay relay) {
        this.outbox = outbox;
        this.relay = relay;
    }

    /** Begins delivering what is ready, without waiting for it. */
    public void startRelay() {
        relay.start();
    }

    /** Waits for what has begun, so that a planned stop leaves nothing half done. */
    @Override
    public void close() {
        relay.close();
    }

    /** @return how many messages were delivered */
    public int relayOutbox() {
        return relay.drain();
    }

    /** Alert on {@code oldest}: it keeps growing when money is stuck. */
    public OutboxPort.Backlog backlog() {
        return outbox.backlog();
    }
}
