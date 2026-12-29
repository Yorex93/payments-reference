package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.RejectIncomingCreditCommand;

/**
 * Driving port: merchant rejection. Starts the market return and does not settle escrow.
 */
public interface RejectIncomingCreditUseCase {
    DecisionResult reject(RejectIncomingCreditCommand command);
}
