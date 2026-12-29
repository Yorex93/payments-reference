package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.ExpireIncomingCreditCommand;

/**
 * Driving port: acceptance timeout. Uses the credit's current version so a merchant
 * who accepted in the meantime wins the optimistic lock.
 */
public interface ExpireIncomingCreditUseCase {
    DecisionResult expire(ExpireIncomingCreditCommand command);
}
