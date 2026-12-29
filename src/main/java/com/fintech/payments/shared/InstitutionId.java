package com.fintech.payments.shared;

/**
 * Destination institution as the routing engine sees it. A demo id, not a real bank code.
 * Rules at {@code INSTITUTION} level match this value; candidates list the institutions they reach.
 */
public record InstitutionId(String value) {
    public InstitutionId {
        value = Limits.require(value, "institution id", Limits.CODE).strip();
    }
}
