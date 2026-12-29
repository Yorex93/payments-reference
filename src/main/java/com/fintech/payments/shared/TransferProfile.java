package com.fintech.payments.shared;

/**
 * Why an outbound transfer exists. {@link #CUSTOMER} is a payout. {@link #INTERNAL}
 * completes with no provider attempt and notifies inbound. {@link #TREASURY} is reserved
 * for institution-to-institution movement. {@link #RETURN} is the Nigeria path: a new
 * transfer that pays the original payer back, created by that market's return strategy
 * rather than by a flag on the incoming credit.
 */
public enum TransferProfile {
    CUSTOMER,
    INTERNAL,
    TREASURY,
    RETURN
}
