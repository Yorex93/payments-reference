package com.fintech.payments.adapter.web.api;

import com.fintech.payments.adapter.web.WebMappings;
import com.fintech.payments.adapter.web.dto.CustomerPaymentPageResponse;
import com.fintech.payments.projection.QueryCustomerPaymentsCommand;
import com.fintech.payments.projection.port.QueryCustomerPaymentsUseCase;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API inbound adapter for the customer payment cursor feed.
 */
@RestController
@Profile({"api", "local"})
@RequestMapping("/api/customers")
public class CustomerPaymentController {
    private final QueryCustomerPaymentsUseCase queryCustomerPayments;

    public CustomerPaymentController(QueryCustomerPaymentsUseCase queryCustomerPayments) {
        this.queryCustomerPayments = queryCustomerPayments;
    }

    @GetMapping("/{accountId}/payments")
    public CustomerPaymentPageResponse payments(
            @PathVariable String accountId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return WebMappings.page(queryCustomerPayments.query(
                WebMappings.valid(() -> new QueryCustomerPaymentsCommand(accountId, cursor, pageSize))));
    }
}
