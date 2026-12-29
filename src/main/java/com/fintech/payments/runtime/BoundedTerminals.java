package com.fintech.payments.runtime;

import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.shared.Money;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/**
 * Terminals with a deadline, and with a share of the relay's deliveries. The relay delivers money too,
 * and terminals that do not answer must not use up what it can do at once. A message that finds no
 * room is tried again later, like any that failed. Calls from inside a command are refused.
 */
public final class BoundedTerminals implements PosTerminalPort {
    private static final String SYSTEM = "terminals";

    private final PosTerminalPort terminals;
    private final Duration limit;
    private final Semaphore room;
    private final OutsideCalls calls;

    public BoundedTerminals(PosTerminalPort terminals, Duration limit, int atOnce, OutsideCalls calls) {
        this.terminals = terminals;
        this.limit = limit;
        this.room = new Semaphore(atOnce);
        this.calls = calls;
    }

    @Override
    public void notifyAcceptanceRequested(UUID creditId, String terminalRef, Money amount, Instant deadline) {
        Commands.requireNoneRunning("a terminal");
        calls.watch(SYSTEM, "notify", () -> Deadline.within(limit, SYSTEM, () -> {
            // In here, so that a call which goes on after its time is up still counts.
            if (!room.tryAcquire()) {
                throw new BulkheadRejectedException(SYSTEM);
            }
            try {
                terminals.notifyAcceptanceRequested(creditId, terminalRef, amount, deadline);
                return null;
            } finally {
                room.release();
            }
        }));
    }
}
