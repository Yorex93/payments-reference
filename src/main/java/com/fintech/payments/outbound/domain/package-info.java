/**
 * Outbound domain model. No ports, no scheme clients, no ledger calls.
 *
 * <p>{@code Transfer} is the aggregate. {@code Attempt} is an entity
 * inside it, so a second send cannot be recorded without going through the aggregate's
 * send-once check. State methods return a new value and bump {@code version}; the
 * repository refuses a write whose expected version is stale.
 */
package com.fintech.payments.outbound.domain;
