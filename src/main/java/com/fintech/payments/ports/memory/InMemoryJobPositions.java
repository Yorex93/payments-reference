package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.JobPositions;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class InMemoryJobPositions implements JobPositions {
    private record Lease(String owner, Instant until) {
    }

    private final Clock clock;
    private final Map<String, Instant> positions = new HashMap<>();
    private final Map<String, Lease> leases = new HashMap<>();

    public InMemoryJobPositions(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Optional<Instant> begin(String job, String owner, Duration lease, Instant first) {
        var held = leases.get(job);
        if (held != null && !held.owner().equals(owner) && held.until().isAfter(clock.instant())) {
            return Optional.empty();
        }
        leases.put(job, new Lease(owner, clock.instant().plus(lease)));
        return Optional.of(positions.getOrDefault(job, first));
    }

    @Override
    public synchronized Optional<Instant> position(String job) {
        return Optional.ofNullable(positions.get(job));
    }

    @Override
    public synchronized void done(String job, String owner, Instant position) {
        if (owns(job, owner)) {
            positions.put(job, position);
            leases.remove(job);
        }
    }

    @Override
    public synchronized void failed(String job, String owner) {
        if (owns(job, owner)) {
            leases.remove(job);
        }
    }

    private boolean owns(String job, String owner) {
        return leases.containsKey(job) && leases.get(job).owner().equals(owner);
    }
}
