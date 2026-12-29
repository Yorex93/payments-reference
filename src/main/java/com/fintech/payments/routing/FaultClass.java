package com.fintech.payments.routing;

/**
 * Who a failed sample is blamed on.
 *
 * <p>{@link #PROVIDER_FAULT} moves the provider's own window, so routing can take that
 * provider out for every institution. {@link #DESTINATION_FAULT} moves only the
 * provider-plus-institution window, because the scheme reached the destination and the
 * destination rejected the payment. Mixing the two would drain a healthy provider after
 * a single bad beneficiary.
 */
public enum FaultClass {
    PROVIDER_FAULT,
    DESTINATION_FAULT
}
