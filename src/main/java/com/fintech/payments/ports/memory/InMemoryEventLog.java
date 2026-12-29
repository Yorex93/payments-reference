package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.CommitLock;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.TransactionalResource;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.DomainEvent;

import java.util.ArrayList;
import java.util.List;

/** Demo {@link EventLog}, in commit order. */
public final class InMemoryEventLog implements EventLog, TransactionalResource {
    private volatile CommitLock commits = new CommitLock();
    private final List<RecordedEvent> events = new ArrayList<>();

    @Override
    public void append(DomainEvent event, CommandContext command) {
        commits.write(() -> {
            events.add(new RecordedEvent(event, command));
        });
    }

    public List<DomainEvent> all() {
        return recorded().stream().map(RecordedEvent::event).toList();
    }

    public List<RecordedEvent> recorded() {
        return commits.read(() -> List.copyOf(events));
    }

    @Override
    public void shareLock(CommitLock lock) {
        this.commits = lock;
    }

    @Override
    public Object snapshot() {
        return List.copyOf(events);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restore(Object snapshot) {
        events.clear();
        events.addAll((List<RecordedEvent>) snapshot);
    }

    public record RecordedEvent(DomainEvent event, CommandContext command) {
    }
}
