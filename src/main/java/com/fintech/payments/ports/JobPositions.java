package com.fintech.payments.ports;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * How far a periodic job has come. One instance at a time may run a job, and the next run goes on
 * where the last one ended, so an outage of all schedulers leaves no gap.
 */
public interface JobPositions {
    /**
     * @param first where to begin if the job has never finished
     * @return where to go on from, or empty while another instance runs it
     */
    Optional<Instant> begin(String job, String owner, Duration lease, Instant first);

    /** How far the job has come, or empty if it has never finished. */
    Optional<Instant> position(String job);

    /** Finished up to here. */
    void done(String job, String owner, Instant position);

    /** Did not finish. The next run repeats it. */
    void failed(String job, String owner);
}
