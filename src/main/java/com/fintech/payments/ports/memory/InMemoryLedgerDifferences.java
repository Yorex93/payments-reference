package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.LedgerDifferences;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class InMemoryLedgerDifferences implements LedgerDifferences {
    private final Clock clock;
    private final Map<UUID, Difference> open = new LinkedHashMap<>();
    private final Map<UUID, Difference> settled = new LinkedHashMap<>();

    public InMemoryLedgerDifferences(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized void found(UUID paymentId, Kind kind, String what) {
        if (!settled.containsKey(paymentId)) {
            open.merge(paymentId, new Difference(paymentId, kind, what, clock.instant()),
                    (known, now) -> new Difference(paymentId, kind, now.what(), known.since()));
        }
    }

    @Override
    public synchronized boolean reopen(UUID paymentId, String what) {
        var explained = settled.get(paymentId);
        if (explained == null || explained.what().equals(what)) {
            return false;
        }
        settled.remove(paymentId);
        found(paymentId, explained.kind(), what);
        return true;
    }

    @Override
    public synchronized void gone(UUID paymentId) {
        settled.remove(paymentId);
        open.remove(paymentId);
    }

    @Override
    public synchronized List<Difference> open(int limit) {
        return open.values().stream().limit(limit).toList();
    }

    @Override
    public synchronized long count() {
        return open.size();
    }

    @Override
    public synchronized boolean settle(UUID paymentId, String read, String actor, String note) {
        var explained = open.get(paymentId);
        if (explained == null) {
            return false;
        }
        if (!explained.what().equals(read)) {
            throw new ChangedSinceReadException(paymentId);
        }
        open.remove(paymentId);
        settled.put(paymentId, explained);
        return true;
    }
}
