package com.fintech.payments.projection.port;

import com.fintech.payments.projection.PaymentFeedPage;
import com.fintech.payments.projection.QueryCustomerPaymentsCommand;

/**
 * Driving port: customer-visible payment feed. Reads the projection, never the
 * aggregates, and pages by keyset cursor.
 */
public interface QueryCustomerPaymentsUseCase {
    PaymentFeedPage query(QueryCustomerPaymentsCommand command);
}
