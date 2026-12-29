/**
 * The consistency points of an outbound transfer. Each command reads current state, checks
 * the rule, and saves through its unit of work. When someone else already did the work, it
 * saves nothing and returns what is there. {@code TransferFlow} orders them and makes the
 * outside calls in between.
 */
package com.fintech.payments.outbound.app.command;
