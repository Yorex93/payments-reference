package com.fintech.payments.routing;

import java.util.Set;

/**
 * Providers that staff have stopped. A stopped provider is skipped even when its health window is
 * healthy, which takes it out of rotation without waiting for samples and without deleting it
 * from the policy. Attempts already sent to it are not cancelled.
 */
public final class KillSwitch {
    private volatile Set<String> stopped = Set.of();

    /** Replaces the whole list, so an instance that missed a change catches up with the next one. */
    public void stopOnly(Set<String> providerCodes) {
        stopped = Set.copyOf(providerCodes);
    }

    public boolean isStopped(String providerCode) {
        return stopped.contains(providerCode);
    }
}
