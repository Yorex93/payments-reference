package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.domain.Transfer;

import java.time.Duration;
import java.util.UUID;

/**
 * Driving port: turn a prepared intent into a transfer, reserve the hold, and send.
 * Confirm is idempotent on {@code (callerId, idempotencyKey)}.
 */
public interface InitiateTransferUseCase {
    Transfer initiate(ConfirmCommand command);

    Transfer initiate(ConfirmCommand command, Duration userWaitBudget);

    Transfer awaitDetached(UUID transferId);
}
