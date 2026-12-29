package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Terminal double. Records the acceptance request the outbox emitted. It does not
 * accept on the merchant's behalf; that decision comes back with an expected version.
 */
public final class InMemoryPosTerminal implements PosTerminalPort {
    public record Notice(UUID creditId, String terminalRef, Money amount, Instant deadline) {
    }

    private final List<Notice> notices = new ArrayList<>();

    @Override
    public synchronized void notifyAcceptanceRequested(UUID creditId, String terminalRef, Money amount, Instant deadline) {
        notices.add(new Notice(creditId, terminalRef, amount, deadline));
    }

    public synchronized List<Notice> notices() {
        return List.copyOf(notices);
    }
}
