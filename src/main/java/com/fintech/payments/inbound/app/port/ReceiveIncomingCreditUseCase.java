package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.providers.spi.ReceiveCommand;

/**
 * Driving port: accept a normalised inbound notification. Dedup is
 * {@code (provider, providerRef)} before insert.
 */
public interface ReceiveIncomingCreditUseCase {
    IncomingCredit receive(ReceiveCommand command);
}
