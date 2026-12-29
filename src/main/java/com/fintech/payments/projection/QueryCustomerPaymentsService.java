package com.fintech.payments.projection;

import com.fintech.payments.projection.port.QueryCustomerPaymentsUseCase;

/**
 * Plain-Java implementation of {@link QueryCustomerPaymentsUseCase}. It reads the
 * customer-payment query and does not open a write transaction.
 */
public final class QueryCustomerPaymentsService implements QueryCustomerPaymentsUseCase {
    private final CustomerPaymentQuery query;

    public QueryCustomerPaymentsService(CustomerPaymentQuery query) {
        this.query = query;
    }

    @Override
    public PaymentFeedPage query(QueryCustomerPaymentsCommand command) {
        return query.page(command.customerAccountId(), command.cursor(), command.pageSize());
    }
}
