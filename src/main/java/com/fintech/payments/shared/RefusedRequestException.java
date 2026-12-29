package com.fintech.payments.shared;

/**
 * The request itself is wrong, nothing was done, and sending it again will not help. The message
 * goes back to the caller. Any other {@link IllegalArgumentException} is a mistake in this
 * service, which must not be reported as the caller's: a payment may be under way.
 */
public class RefusedRequestException extends IllegalArgumentException {
    public RefusedRequestException(String message) {
        super(message);
    }

    public RefusedRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
