package com.fintech.payments.shared;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.LongStream;

/**
 * A new aggregate state together with the events that explain it. Transitions return
 * this instead of the bare state, and repositories accept only this, so a model cannot
 * be saved without saying what happened to it.
 */
public record Change<T>(T state, List<DomainEvent> events) {
    public Change {
        if (state == null) {
            throw new IllegalArgumentException("a change needs a state");
        }
        events = List.copyOf(events);
        if (events.isEmpty()) {
            throw new IllegalArgumentException("a change needs at least one event");
        }
    }

    /**
     * Every version from {@code firstVersion} to the new state needs an event, in order.
     * Stores check this, so a gap in the stream cannot be saved.
     */
    public void requireComplete(UUID id, long firstVersion, long lastVersion) {
        var described = events.stream().map(DomainEvent::aggregateVersion).distinct().toList();
        var expected = LongStream.rangeClosed(firstVersion, lastVersion).boxed().toList();
        var foreign = events.stream().anyMatch(event -> !event.aggregateId().equals(id));
        if (foreign || expected.isEmpty() || !described.equals(expected)) {
            throw new IllegalStateException("events do not describe versions " + expected + " of " + id);
        }
    }

    /** Applies the next transition, keeping the events of both. */
    public Change<T> then(Function<T, Change<T>> transition) {
        var next = transition.apply(state);
        var all = new ArrayList<>(events);
        all.addAll(next.events());
        return new Change<>(next.state(), all);
    }
}
