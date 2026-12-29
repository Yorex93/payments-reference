package com.fintech.payments.inbound.app.port;

import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.RequestIncomingCreditReturnCommand;

/**
 * Driving port: customer-requested return of a credited inbound payment.
 */
public interface RequestIncomingCreditReturnUseCase {
    DecisionResult requestReturn(RequestIncomingCreditReturnCommand command);
}
