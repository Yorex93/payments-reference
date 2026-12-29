package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.providers.spi.RawInboundMessage;

/**
 * Driving port: normalise a raw inbound provider notification and receive the credit.
 */
public interface HandleInboundNotificationUseCase {
    IncomingCredit handle(RawInboundMessage message);
}
