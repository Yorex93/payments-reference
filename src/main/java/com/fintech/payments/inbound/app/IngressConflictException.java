package com.fintech.payments.inbound.app;

/**
 * A provider reused a reference for a different payment. Answering with the first one would hide
 * money that arrived, or a provider's mistake, from everyone.
 */
public final class IngressConflictException extends IllegalStateException {
    public IngressConflictException() {
        super("this provider reference was used for another payment");
    }
}
