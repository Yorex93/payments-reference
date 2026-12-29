package com.fintech.payments.routing;

/**
 * How specific a routing rule is. The engine applies the most specific level that has
 * any rule and ignores the rest: {@link #INSTITUTION}, then {@link #GROUP}, then
 * {@link #DEFAULT}.
 */
public enum RuleLevel {
    INSTITUTION,
    GROUP,
    DEFAULT
}
