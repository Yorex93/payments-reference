package com.fintech.payments.projection;

/**
 * Which aggregate produced the row. Pagination uses this as part of the keyset so two
 * sources that share a timestamp still have a total order.
 */
public enum CustomerPaymentSource {
    TRANSFER,
    INCOMING_CREDIT,
    CREDIT_RETURN,
    INTERNAL_TRANSFER
}
