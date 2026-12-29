package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.shared.CommandContext;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Demo {@link CommandLog}. */
public final class InMemoryCommandLog implements CommandLog, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final ConcurrentHashMap<UUID, CommandContext> commands = new ConcurrentHashMap<>();

    @Override
    public void record(CommandContext command) {
        commits.write(() -> {
            commands.put(command.commandId(), command);
        });
    }

    @Override
    public boolean committed(UUID commandId) {
        return commits.read(() -> commands.containsKey(commandId));
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public Object snapshot() {
        return Map.copyOf(commands);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restore(Object snapshot) {
        Rollback.restore(commands, (Map<UUID, CommandContext>) snapshot);
    }
}
