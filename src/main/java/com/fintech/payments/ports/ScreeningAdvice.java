package com.fintech.payments.ports;

/**
 * What screening will allow the payment to do next. {@link #ALLOW} and {@link #WARN}
 * proceed. {@link #CHALLENGE} parks an inbound credit in review and rejects an outbound
 * transfer. {@link #BLOCK} rejects outbound and holds an inbound credit in escrow for staff. The advice is
 * a port result so the aggregates do not embed a sanctions ruleset.
 */
public enum ScreeningAdvice {
    ALLOW,
    WARN,
    CHALLENGE,
    BLOCK
}
