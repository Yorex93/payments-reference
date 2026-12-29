package com.fintech.payments.shared;

/**
 * The four demo markets. This enum names a fixture and its currency. It is not a place
 * to hang scheme behaviour: that would become {@code switch (market)} inside the
 * aggregates. Adapters, {@code Destination} subtypes, and {@code ReturnStrategy}
 * implementations are the extension points.
 */
public enum Market {
    NG,
    KE,
    EG,
    ZA;

    public Currency currency() {
        return switch (this) {
            case NG -> Currency.NGN;
            case KE -> Currency.KES;
            case EG -> Currency.EGP;
            case ZA -> Currency.ZAR;
        };
    }
}
