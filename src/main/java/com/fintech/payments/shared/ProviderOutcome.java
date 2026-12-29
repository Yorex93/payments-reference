package com.fintech.payments.shared;

/**
 * The only answers a provider port may return. The outbound and inbound services switch
 * on this type instead of on a market, which is why failover policy lives in one place.
 *
 * <p>{@link Succeeded} is final and captures the hold or completes the return.
 * {@link Accepted} means the scheme has the instruction and will call back; the attempt
 * stays open. {@link Failed} is definite, and failover is allowed only when
 * {@code moneyMoved} is false. {@link Unknown} never failsover and never releases a hold:
 * the request may have reached the scheme.
 *
 * <p>Reasons and references are cut to {@link Limits}. Providers write what they like, and text
 * that did not fit its column would keep the outcome from ever being saved, with the hold in place.
 */
public sealed interface ProviderOutcome {
    /** Whether this answer says, or allows, that the beneficiary has been paid. */
    default boolean mayHavePaid() {
        return switch (this) {
            case Succeeded _ -> true;
            case Failed failed -> failed.moneyMoved();
            case Accepted _, Unknown _ -> false;
        };
    }

    record Succeeded(String providerRef) implements ProviderOutcome {
        public Succeeded {
            providerRef = text(providerRef, Limits.IDENTIFIER);
        }
    }

    record Accepted(String providerRef) implements ProviderOutcome {
        public Accepted {
            providerRef = text(providerRef, Limits.IDENTIFIER);
        }
    }

    /**
     * Definite provider failure. Failover is allowed only when {@code moneyMoved} is false.
     * When money has already moved, the hold stays and no other provider is tried.
     */
    record Failed(boolean moneyMoved, String reason) implements ProviderOutcome {
        public Failed {
            reason = text(reason, Limits.REASON);
        }
    }

    /**
     * Indeterminate. Status query may resolve it later. Until then the attempt stays open
     * and the ledger hold, or the inbound escrow, stays where it is.
     */
    record Unknown(String reason) implements ProviderOutcome {
        public Unknown {
            reason = text(reason, Limits.REASON);
        }
    }

    private static String text(String value, int longest) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("provider outcome detail is required");
        }
        return Limits.shorten(value.strip(), longest);
    }
}
