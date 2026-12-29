package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.app.ProviderCallbackCommand;
import com.fintech.payments.outbound.domain.Transfer;

/**
 * Driving port: apply a provider webhook to the open attempt. A duplicate or late
 * callback for a closed attempt is ignored so the hold cannot be captured twice.
 */
public interface HandleProviderCallbackUseCase {
    Transfer handle(ProviderCallbackCommand command);
}
