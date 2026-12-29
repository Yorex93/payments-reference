package com.fintech.payments.shared;

/**
 * Minor units only, so a decimal scale cannot drift between markets. Addition refuses a
 * currency mismatch rather than converting; conversion is not this context's job.
 * Zero is allowed so a balance can be expressed, but payment commands reject a non-positive amount.
 */
public record Money(long amountMinor, Currency currency) {
    public Money {
        if (amountMinor < 0) {
            throw new IllegalArgumentException("amountMinor must be >= 0");
        }
        if (currency == null) {
            throw new IllegalArgumentException("currency is required");
        }
    }

    public static Money zero(Currency currency) {
        return new Money(0, currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(amountMinor, other.amountMinor), currency);
    }

    public boolean sameCurrency(Money other) {
        return currency == other.currency;
    }

    private void requireSameCurrency(Money other) {
        if (other == null || currency != other.currency) {
            throw new IllegalArgumentException("currency mismatch");
        }
    }
}
