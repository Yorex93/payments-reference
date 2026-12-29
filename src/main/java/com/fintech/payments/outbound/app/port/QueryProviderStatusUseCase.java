package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.domain.Transfer;

import java.util.UUID;

/**
 * Driving port: status-query an open {@code UNKNOWN} or {@code PENDING} transfer.
 * The query never releases a hold by itself.
 */
public interface QueryProviderStatusUseCase {
    Transfer query(UUID transferId);
}
