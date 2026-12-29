package com.fintech.payments.ports;

import com.fintech.payments.shared.Money;

import java.time.Instant;
import java.util.UUID;

/**
 * Tells a terminal that a virtual-account credit is waiting for the merchant. The
 * notification is not the acceptance itself; acceptance comes back through
 * {@code payments-api} with the credit id and the expected version.
 */
public interface PosTerminalPort {
    void notifyAcceptanceRequested(UUID creditId, String terminalRef, Money amount, Instant deadline);
}
