package com.fintech.payments.projection;

/**
 * Maps an aggregate state name onto a customer-facing status.
 *
 * <p>The mapping is explicit so a new internal state cannot fall through as its own
 * name. {@code SUBMITTED} and {@code UNKNOWN} both become {@link CustomerPaymentStatus#PROCESSING}.
 * {@code UNKNOWN} is never returned.
 */
public final class CustomerStatusMapper {
    private CustomerStatusMapper() {
    }

    public static CustomerPaymentStatus customerStatus(CustomerPaymentSource source, String internalState) {
        if (internalState == null || internalState.isBlank()) {
            throw new IllegalArgumentException("internal state is required");
        }
        return switch (source) {
            case TRANSFER, INTERNAL_TRANSFER -> outbound(internalState);
            case INCOMING_CREDIT -> inbound(internalState);
            case CREDIT_RETURN -> creditReturn(internalState);
        };
    }

    private static CustomerPaymentStatus outbound(String state) {
        return switch (state) {
            case "RECEIVED", "VALIDATED", "FUNDS_RESERVED" -> CustomerPaymentStatus.PENDING;
            // SUBMITTED is an open send. UNKNOWN is the same customer fact: still in flight.
            case "SUBMITTED", "PENDING", "UNKNOWN" -> CustomerPaymentStatus.PROCESSING;
            case "COMPLETED" -> CustomerPaymentStatus.COMPLETED;
            case "FAILED", "FUNDS_RELEASED", "REJECTED" -> CustomerPaymentStatus.FAILED;
            default -> throw new IllegalArgumentException("unmapped outbound state " + state);
        };
    }

    private static CustomerPaymentStatus inbound(String state) {
        return switch (state) {
            case "RECEIVED", "SCREENING" -> CustomerPaymentStatus.PENDING;
            // A blocked payment looks like any other delay: telling the customer could tip them off.
            case "IN_REVIEW", "BLOCKED", "AWAITING_ACCEPTANCE", "RETURN_PENDING" -> CustomerPaymentStatus.PROCESSING;
            case "CREDITED" -> CustomerPaymentStatus.COMPLETED;
            case "RETURNED" -> CustomerPaymentStatus.RETURNED;
            default -> throw new IllegalArgumentException("unmapped inbound state " + state);
        };
    }

    private static CustomerPaymentStatus creditReturn(String state) {
        return switch (state) {
            // UNKNOWN on a return is still in flight: the money may already have left.
            case "FUNDING", "REQUESTED", "SUBMITTED", "UNKNOWN" -> CustomerPaymentStatus.PROCESSING;
            case "COMPLETED" -> CustomerPaymentStatus.COMPLETED;
            case "FAILED", "CANCELLED" -> CustomerPaymentStatus.FAILED;
            default -> throw new IllegalArgumentException("unmapped credit-return state " + state);
        };
    }
}
