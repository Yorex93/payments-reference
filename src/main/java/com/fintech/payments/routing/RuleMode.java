package com.fintech.payments.routing;

/**
 * What a rule does inside its level. {@link #PIN} forces one provider or yields no route.
 * {@link #EXCLUDE} removes a provider. {@link #PREFER} sorts those providers ahead of the
 * others, then lets the policy strategy order each side.
 */
public enum RuleMode {
    PREFER,
    PIN,
    EXCLUDE
}
