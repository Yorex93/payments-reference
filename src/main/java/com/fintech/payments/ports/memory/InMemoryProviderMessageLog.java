package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.ProviderMessageLog;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Demo {@link ProviderMessageLog}. Keeps the latest messages only, so a long demo does not fill the memory. */
public final class InMemoryProviderMessageLog implements ProviderMessageLog {
    private static final int KEPT = 1_000;
    private final LinkedHashMap<UUID, Message> messages = new LinkedHashMap<>();
    private final Map<UUID, Refused> refused = new LinkedHashMap<>();

    @Override
    public synchronized void received(Message message) {
        messages.put(message.id(), message);
        if (messages.size() > KEPT) {
            refused.remove(messages.pollFirstEntry().getKey());
        }
    }

    @Override
    public synchronized void refused(UUID id, int status) {
        refused.put(id, new Refused(messages.get(id), status, Instant.now()));
    }

    @Override
    public synchronized List<Refused> refused(int limit) {
        return refused.values().stream().limit(limit).toList();
    }

    @Override
    public synchronized long countRefused() {
        return refused.size();
    }

    @Override
    public synchronized boolean handled(UUID id, String actor, String note) {
        return refused.remove(id) != null;
    }

    public synchronized List<Message> all() {
        return List.copyOf(messages.values());
    }
}
