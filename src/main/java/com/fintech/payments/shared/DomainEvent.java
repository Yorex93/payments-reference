package com.fintech.payments.shared;

import java.time.Instant;
import java.util.UUID;

/**
 * Facts the outbox carries to the event log. {@code eventId} is its own UUIDv4, not the
 * aggregate id, so a consumer can dedupe the notice. {@code aggregateVersion} is the
 * version that produced the fact; consumers that have already applied a higher version
 * can drop an older redelivery. Each context declares its own events, so this type is
 * open; {@code shared} must not know them.
 */
public interface DomainEvent {

    UUID eventId();

    String type();

    UUID aggregateId();

    long aggregateVersion();

    Instant occurredAt();
}
