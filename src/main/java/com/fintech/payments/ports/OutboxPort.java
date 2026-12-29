package com.fintech.payments.ports;

import com.fintech.payments.shared.CommandContext;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * Work owed to the outside world, stored in the same transaction as the state that caused
 * it. Money is spread over {@link #PARTITIONS} partitions and everything else over as many
 * others, so neither waits in a partition where the other is slow. A relay leases a partition
 * before reading it, so instances share the work instead of repeating it.
 */
public interface OutboxPort extends UndeliveredMessages {
    int PARTITIONS = 64;

    static int partitionOf(String stream) {
        var partition = Math.floorMod(stream.hashCode(), PARTITIONS);
        return isMoney(stream) ? partition : PARTITIONS + partition;
    }

    static boolean isMoney(String stream) {
        return stream.startsWith(OutboxIntent.MONEY);
    }

    void append(OutboxIntent intent, CommandContext command);

    /** Partitions with at least one message ready to deliver. */
    List<Integer> readyPartitions();

    /** Takes or renews the partition. False while another owner's lease is running. */
    boolean lease(int partition, String owner, Duration duration);

    void release(int partition, String owner);

    /**
     * Unpublished messages of one partition, oldest first. A stream whose next message is
     * waiting for a retry is left out entirely, so nothing overtakes it.
     */
    List<OutboxMessage> ready(int partition, int limit);

    void markPublished(Collection<OutboxMessage> messages);

    /** Records a failed delivery. The message, and its stream, wait until {@code retryAt}. */
    void postpone(OutboxMessage message, Instant retryAt);

    Backlog backlog();

    /**
     * The ages say more than the count: they grow when something is stuck.
     *
     * @param oldest       of the messages about money
     * @param oldestOther  of those for terminals and for what customers see
     */
    record Backlog(long messages, Duration oldest, Duration oldestOther) {
        public Backlog(long messages, Duration oldest) {
            this(messages, oldest, Duration.ZERO);
        }
    }
}
