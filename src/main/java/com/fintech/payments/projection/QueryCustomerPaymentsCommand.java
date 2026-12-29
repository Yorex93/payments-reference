package com.fintech.payments.projection;

/**
 * Customer feed query. {@code cursor} is the opaque keyset token from the previous page.
 */
public record QueryCustomerPaymentsCommand(String customerAccountId, String cursor, int pageSize) {
    public static final int LARGEST_PAGE = 100;

    public QueryCustomerPaymentsCommand {
        if (customerAccountId == null || customerAccountId.isBlank()) {
            throw new IllegalArgumentException("customerAccountId is required");
        }
        if (pageSize < 1 || pageSize > LARGEST_PAGE) {
            throw new IllegalArgumentException("pageSize must be from 1 to " + LARGEST_PAGE);
        }
    }
}
