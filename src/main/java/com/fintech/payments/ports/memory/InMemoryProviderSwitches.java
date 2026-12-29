package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.ProviderSwitches;

import java.util.Set;
import java.util.TreeSet;

/** {@link ProviderSwitches} for one process. */
public final class InMemoryProviderSwitches implements ProviderSwitches {
    private final Set<String> stopped = new TreeSet<>();

    @Override
    public synchronized void record(String providerCode, boolean stop, String actor, String reason) {
        if (stop) {
            stopped.add(providerCode);
        } else {
            stopped.remove(providerCode);
        }
    }

    @Override
    public synchronized Set<String> stopped() {
        return Set.copyOf(stopped);
    }
}
