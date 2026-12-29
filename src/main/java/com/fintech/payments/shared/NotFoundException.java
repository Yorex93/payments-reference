package com.fintech.payments.shared;

/** The request names something that is not here. */
public final class NotFoundException extends RefusedRequestException {
    public NotFoundException(String message) {
        super(message);
    }
}
