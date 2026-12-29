package com.fintech.payments.runtime;

/**
 * The provider bulkhead had no permit before the acquire timeout. The call did not
 * reach the scheme, so the outbound service may treat this as a definite failure with
 * {@code moneyMoved == false} and fail over if policy allows.
 */
public final class BulkheadRejectedException extends RuntimeException {
    private final String providerCode;

    public BulkheadRejectedException(String providerCode) {
        super("provider bulkhead exhausted for " + providerCode);
        this.providerCode = providerCode;
    }

    public String providerCode() {
        return providerCode;
    }
}
