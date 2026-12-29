package com.fintech.payments.runtime;

/** The provider did not answer in time. The request may have arrived all the same. */
public final class ProviderTimeoutException extends RuntimeException {
    ProviderTimeoutException(String provider) {
        super("no answer in time from " + provider);
    }
}
