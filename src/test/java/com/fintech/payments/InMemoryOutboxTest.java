package com.fintech.payments;

import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;

class InMemoryOutboxTest extends OutboxContract {
    private final InMemoryOutbox outbox = new InMemoryOutbox(clock);
    private final InMemoryTransactionRunner transactions = new InMemoryTransactionRunner(outbox);

    @Override
    protected OutboxPort outbox() {
        return outbox;
    }

    @Override
    protected void inTransaction(Runnable work) {
        transactions.inTransaction(work::run);
    }
}
