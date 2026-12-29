package com.fintech.payments.outbound.app.port;

import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.PaymentIntent;


/**
 * Driving port: quote a transfer without reserving funds or calling a provider.
 */
public interface PrepareTransferUseCase {
    PaymentIntent prepare(PrepareCommand command);
}
