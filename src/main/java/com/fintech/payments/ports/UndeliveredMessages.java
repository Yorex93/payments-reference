package com.fintech.payments.ports;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Outbox messages that a person has to look at, because trying again has not helped. */
public interface UndeliveredMessages {
    /** About eight minutes of trying. An outage of the ledger looks the same, so check that first. */
    int FAILING_AFTER = 8;

    /** Money first, and of each kind the longest waiting first. */
    List<Failing> failing(int limit);

    /**
     * Gives up delivering a message, so that what waits behind it goes on. It is kept, with who decided it
     * and why. Whoever does this has made the posting by hand, or knows that it is not needed.
     *
     * @return false if it is not failing: it was delivered, or set aside already, or is still being tried
     */
    boolean setAside(UUID id, String actor, String note);

    /**
     * @param what    the stored name of the message, such as {@code capture_hold}
     * @param posting null if it is not a posting, or if this release cannot read it
     */
    record Failing(UUID id, String stream, String what, int attempts, Instant since, LedgerPosting posting) {
    }
}
