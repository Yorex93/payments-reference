package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.domain.Transfer;

import java.util.UUID;

/** Driving port: continue a transfer whose worker stopped between two steps. */
public interface RecoverTransferUseCase {
    Transfer recover(UUID transferId);
}
