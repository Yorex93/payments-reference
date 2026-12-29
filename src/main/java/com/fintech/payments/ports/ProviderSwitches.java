package com.fintech.payments.ports;

import java.util.Set;

/** Providers that staff have stopped, shared by every instance. */
public interface ProviderSwitches {
    /** Keeps who changed it and why. The latest change decides. */
    void record(String providerCode, boolean stopped, String actor, String reason);

    Set<String> stopped();
}
