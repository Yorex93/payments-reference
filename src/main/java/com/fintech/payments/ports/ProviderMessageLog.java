package com.fintech.payments.ports;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Keeps what providers sent, word for word, so that a disagreement can be settled later. */
public interface ProviderMessageLog {
    /** Stores the message by itself, before it is read. If this throws, the message must be refused so it is sent again. */
    void received(Message message);

    /** The service could not use it and the provider will not repeat it, so a person has to look. */
    void refused(UUID id, int status);

    /** What was refused and not handled yet, oldest first. */
    List<Refused> refused(int limit);

    long countRefused();

    /** @return false if it is not waiting to be handled */
    boolean handled(UUID id, String actor, String note);

    /** @param correlationId shared with every command the message causes */
    record Message(UUID id, String path, String body, String correlationId) {
    }

    record Refused(Message message, int status, Instant refusedAt) {
    }
}
