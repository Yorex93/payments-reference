package com.fintech.payments.shared;

/**
 * Currencies of the four demo markets. One currency per market, checked when a command
 * is accepted, so a naira amount cannot be submitted on a shilling destination.
 */
public enum Currency {
    NGN,
    KES,
    EGP,
    ZAR
}
