package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.app.AcceptIncomingCreditCommand;
import com.fintech.payments.inbound.app.DecisionResult;

/**
 * Driving port: merchant acceptance. The expected version is the merchant's read;
 * a concurrent timeout wins the optimistic lock and this call returns {@code Unchanged}.
 */
public interface AcceptIncomingCreditUseCase {
    DecisionResult accept(AcceptIncomingCreditCommand command);
}
