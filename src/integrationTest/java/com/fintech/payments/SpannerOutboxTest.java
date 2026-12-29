package com.fintech.payments;

import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.runtime.OutboxRelay;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.google.cloud.Timestamp;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Value;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The relay on a durable outbox shared by several instances. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerOutboxTest extends OutboxContract {
    private static final Money AMOUNT = new Money(100, Market.NG.currency());

    private DatabaseClient database;
    private PaymentStores stores;

    @BeforeEach
    void emptyDatabase() {
        database = SpannerContainer.freshDatabase();
        stores = PaymentStores.spanner(database, clock);
    }

    @Override
    protected OutboxPort outbox() {
        return stores.outbox();
    }

    @Override
    protected void inTransaction(Runnable work) {
        stores.transactions().inTransaction(work::run);
    }

    @Test
    void onePaymentIsDeliveredInOrderWithinAndAcrossCommits() {
        var payment = UUID.randomUUID();
        append(payment, "1", "2", "3");
        append(payment, "4");
        append(payment, "5", "6");
        var seen = new ConcurrentLinkedQueue<OutboxMessage>();

        relay("a", seen::add).drain();

        assertEquals(List.of("1", "2", "3", "4", "5", "6"), seen.stream().map(OutboxContract::key).toList());
        assertEquals(COMMAND, seen.peek().command());
        assertEquals(0, stores.outbox().backlog().messages());
        assertTrue(stores.outbox().readyPartitions().isEmpty());
    }

    @Test
    void instancesShareTheWorkWithoutRepeatingIt() throws Exception {
        for (var index = 0; index < 60; index++) {
            append(UUID.randomUUID(), "key-" + index);
        }
        var deliveries = new ConcurrentHashMap<String, Integer>();
        var threads = new ArrayList<Thread>();
        for (var instance : List.of("a", "b", "c")) {
            threads.add(Thread.ofVirtual().start(relay(instance, message -> deliveries.merge(key(message), 1, Integer::sum))::drain));
        }
        for (var thread : threads) {
            thread.join();
        }
        relay("last", message -> deliveries.merge(key(message), 1, Integer::sum)).drain();

        assertEquals(60, deliveries.size());
        assertTrue(deliveries.values().stream().allMatch(times -> times == 1), deliveries.toString());
    }

    @Test
    void aFailedMessageWaitsWithItsPaymentAndIsThenDelivered() {
        var stuck = UUID.randomUUID();
        append(stuck, "stuck-1", "stuck-2");
        append(UUID.randomUUID(), "fine");
        var seen = new ConcurrentLinkedQueue<String>();
        var down = new boolean[] {true};
        var tries = new AtomicInteger();
        var relay = relay("a", message -> {
            tries.addAndGet(key(message).equals("stuck-1") ? 1 : 0);
            if (down[0] && key(message).equals("stuck-1")) {
                throw new IllegalStateException("demo ledger down");
            }
            seen.add(key(message));
        });

        assertEquals(1, relay.drain());
        assertEquals(0, relay.drain());
        assertEquals(1, tries.get(), "it was retried without waiting");
        assertEquals(2, stores.outbox().backlog().messages());
        down[0] = false;
        clock.advance(Duration.ofMinutes(1));
        assertEquals(2, relay.drain());
        assertEquals(List.of("fine", "stuck-1", "stuck-2"), List.copyOf(seen));
    }

    /** The next release wrote it, or it is damaged. It waits, with its own payment and no other. */
    @Test
    void aMessageThatCannotBeReadHoldsUpItsOwnPaymentOnly() {
        var other = UUID.randomUUID();
        append(other, "before");
        var partition = OutboxPort.partitionOf("money:" + other);
        appendUnreadable(partition, "money:unreadable");
        append(other, "after");
        var seen = new ConcurrentLinkedQueue<String>();
        var relay = relay("a", message -> seen.add(key(message)));

        relay.drain();

        assertEquals(List.of("before", "after"), List.copyOf(seen));
        assertEquals(1, stores.outbox().backlog().messages(), "it is kept");
        clock.advance(Duration.ofHours(1));
        assertEquals(0, relay.drain());
        assertEquals(1, stores.outbox().backlog().messages());
    }

    /** During an outage of the ledger every partition would otherwise look ready, and be leased for nothing. */
    @Test
    void aPartitionWhoseOnlyPaymentWaitsIsNotReady() {
        append(UUID.randomUUID(), "first", "second");
        var partition = stores.outbox().readyPartitions().getFirst();
        stores.outbox().postpone(stores.outbox().ready(partition, 10).getFirst(), clock.instant().plusSeconds(300));

        assertEquals(List.of(), stores.outbox().readyPartitions());
        clock.advance(Duration.ofMinutes(6));
        assertEquals(List.of(partition), stores.outbox().readyPartitions());
    }

    /** An outage of the ledger leaves thousands of messages behind the ones that wait. The others still go out. */
    @Test
    void aLongBlockedBacklogDoesNotHideWhatIsReady() {
        var retry = Timestamp.ofTimeSecondsAndNanos(clock.instant().plusSeconds(300).getEpochSecond(), 0);
        for (var batch = 0; batch < 16; batch++) {
            var rows = new ArrayList<Mutation>();
            for (var payment = 0; payment < 250; payment++) {
                var stream = "money:" + UUID.randomUUID();
                for (var sequence = 0; sequence < 4; sequence++) {
                    var row = row(OutboxPort.partitionOf(stream), stream, sequence);
                    rows.add((sequence == 0 ? row.set("retry_at").to(retry) : row).build());
                }
            }
            database.write(rows);
        }
        var healthy = UUID.randomUUID();
        append(healthy, "healthy");

        var ready = assertTimeout(Duration.ofSeconds(4), () -> stores.outbox().readyPartitions());

        assertEquals(List.of(OutboxPort.partitionOf("money:" + healthy)), ready);
    }

    /** Workers were away for a while. The first read of the backlog must not take longer than a query may. */
    @Test
    void aLongBacklogInOnePartitionIsStillRead() {
        var waits = "money:waits";
        var retry = Timestamp.ofTimeSecondsAndNanos(clock.instant().plusSeconds(300).getEpochSecond(), 0);
        database.write(List.of(row(3, waits, 0).set("retry_at").to(retry).build(), row(3, waits, 1).build()));
        for (var batch = 0; batch < 4; batch++) {
            var rows = new ArrayList<Mutation>();
            for (var payment = 0; payment < 1_000; payment++) {
                rows.add(row(3, "money:" + batch + "-" + payment, 0, """
                        {"type": "release_hold", "schema_version": 1, "data": {"transferId": "%s",
                         "amount": {"amountMinor": 1, "currency": "NGN"}, "sourceAccount": "demo", "key": "demo"}}""".formatted(UUID.randomUUID())).build());
            }
            database.write(rows);
        }

        var ready = assertTimeout(Duration.ofSeconds(4), () -> stores.outbox().ready(3, 200));

        assertEquals(200, ready.size());
        assertTrue(ready.stream().noneMatch(message -> message.stream().equals(waits)));
    }

    private void appendUnreadable(int partition, String stream) {
        database.write(List.of(row(partition, stream, 0).build()));
    }

    private static Mutation.WriteBuilder row(int partition, String stream, int sequence) {
        return row(partition, stream, sequence, "{\"type\": \"from_the_next_release\", \"schema_version\": 1, \"data\": {}}");
    }

    private static Mutation.WriteBuilder row(int partition, String stream, int sequence, String intent) {
        return Mutation.newInsertBuilder("outbox").set("partition_id").to(partition)
                .set("committed_at").to(Value.COMMIT_TIMESTAMP).set("message_id").to(UUID.randomUUID().toString())
                .set("sequence").to(sequence).set("stream").to(stream)
                .set("intent").to(Value.json(intent))
                .set("command_id").to(UUID.randomUUID().toString()).set("command_name").to("Demo")
                .set("principal_kind").to(new Principal.SystemJob("demo").kind()).set("principal_id").to("demo").set("correlation_id").to("demo")
                .set("attempts").to(0);
    }

    private OutboxRelay relay(String owner, Consumer<OutboxMessage> delivery) {
        return new OutboxRelay(stores.outbox(), delivery, clock, owner, 64);
    }
}
