package com.fintech.payments.outbound.app;

/** The quote was used or has expired. The customer needs a new one. */
public final class QuoteNotUsableException extends IllegalStateException {
    public QuoteNotUsableException(String message) {
        super(message);
    }
}
