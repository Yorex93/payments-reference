package com.fintech.payments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.UndeliveredMessages;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What every outbox has to do. It runs against the one in memory and the one in Spanner, because
 * most tests trust the first to behave like the second.
 */
abstract class OutboxContract {
    private static final Money AMOUNT = new Money(100, Market.NG.currency());
    protected static final CommandContext COMMAND = new CommandContext(
            UUID.randomUUID(), "DemoCommand", new Principal.Merchant("demo"), "demo-trace", UUID.randomUUID());

    protected final TestClock clock = new TestClock();

    protected abstract OutboxPort outbox();

    protected abstract void inTransaction(Runnable work);

    @Test
    void messagesOfOnePaymentAreReadInTheOrderTheyWereWritten() {
        var payment = UUID.randomUUID();
        append(payment, "1", "2");
        append(payment, "3");

        assertEquals(List.of("1", "2", "3"), ready(payment, 10));
        assertEquals(List.of("1", "2"), ready(payment, 2), "no more than asked for");
        var first = messages(payment, 10).getFirst();
        assertEquals(COMMAND, first.command());
        assertEquals(new OutboxIntent.CaptureHold(payment, AMOUNT, null, "1"), first.intent());
        assertEquals(OutboxPort.partitionOf(first.stream()), first.partition());
    }

    @Test
    void aDeliveredMessageIsNotReadAgain() {
        var payment = UUID.randomUUID();
        append(payment, "1", "2");

        outbox().markPublished(messages(payment, 1));

        assertEquals(List.of("2"), ready(payment, 10));
        outbox().markPublished(messages(payment, 10));
        assertEquals(List.of(), ready(payment, 10));
        assertEquals(List.of(), outbox().readyPartitions());
        assertEquals(new OutboxPort.Backlog(0, Duration.ZERO), outbox().backlog());
    }

    @Test
    void aFailedMessageHoldsBackItsPaymentUntilItsTimeAndNoOther() {
        var failing = UUID.randomUUID();
        var other = inTheSamePartitionAs(failing);
        append(failing, "1", "2");
        append(other, "3");

        outbox().postpone(messages(failing, 1).getFirst(), clock.instant().plus(Duration.ofMinutes(1)));

        assertEquals(List.of("3"), ready(failing, 10), "2 must not overtake 1");
        clock.advance(Duration.ofMinutes(1));
        assertEquals(List.of("1", "2", "3"), ready(failing, 10));
        assertEquals(1, messages(failing, 1).getFirst().attempts());
        assertEquals(0, messages(failing, 2).getLast().attempts());
    }

    @Test
    void aPartitionIsReadyOnlyWhileItHasSomethingToDeliver() {
        var payment = UUID.randomUUID();
        append(payment, "1");
        var partition = messages(payment, 1).getFirst().partition();
        assertEquals(List.of(partition), outbox().readyPartitions());

        outbox().postpone(messages(payment, 1).getFirst(), clock.instant().plus(Duration.ofMinutes(1)));

        assertEquals(List.of(), outbox().readyPartitions());
        clock.advance(Duration.ofMinutes(1));
        assertEquals(List.of(partition), outbox().readyPartitions());
    }

    @Test
    void aWaitingMessageStillCountsAsBacklog() {
        var payment = UUID.randomUUID();
        append(payment, "1");
        outbox().postpone(messages(payment, 1).getFirst(), clock.instant().plus(Duration.ofHours(1)));

        assertEquals(1, outbox().backlog().messages());
    }

    /** Somebody closed the account in the ledger, say. Without this its payment would be stuck for ever. */
    @Test
    void aMessageThatKeepsFailingCanBeSetAsideAndItsPaymentGoesOn() {
        var payment = UUID.randomUUID();
        append(payment, "1", "2");
        var first = messages(payment, 1).getFirst();
        for (var attempt = 1; attempt < UndeliveredMessages.FAILING_AFTER; attempt++) {
            outbox().postpone(first, clock.instant());
        }
        assertEquals(List.of(), outbox().failing(10), "it may still succeed by itself");
        assertFalse(outbox().setAside(first.id(), "demo-officer", "too early"));

        outbox().postpone(first, clock.instant().plus(Duration.ofHours(1)));
        var failing = outbox().failing(10);
        assertEquals(List.of(first.id()), failing.stream().map(UndeliveredMessages.Failing::id).toList());
        assertEquals(first.stream(), failing.getFirst().stream());
        assertEquals(UndeliveredMessages.FAILING_AFTER, failing.getFirst().attempts());
        assertEquals("capture_hold", failing.getFirst().what());

        assertTrue(outbox().setAside(first.id(), "demo-officer", "posted by hand"));
        assertFalse(outbox().setAside(first.id(), "demo-officer", "again"));
        assertEquals(List.of(), outbox().failing(10));
        assertEquals(List.of("2"), ready(payment, 10), "what waited behind it goes on");
        assertEquals(1, outbox().backlog().messages());
    }

    /** A terminal that is switched off must not page somebody about the ledger, or hide it when the page is true. */
    @Test
    void onlyMoneyCountsAsMoneyThatIsLate() {
        askTerminal();
        clock.advance(Duration.ofMinutes(10));

        // Zero or not, because Spanner stamps its rows with a clock that a test cannot move.
        assertEquals(Duration.ZERO, outbox().backlog().oldest(), "no money waits");
        assertNotEquals(Duration.ZERO, outbox().backlog().oldestOther());
        assertEquals(1, outbox().backlog().messages());

        append(UUID.randomUUID(), "1");
        clock.advance(Duration.ofMinutes(3));
        assertNotEquals(Duration.ZERO, outbox().backlog().oldest(), "now some does");
    }

    @Test
    void aFailingPostingIsListedBeforeOlderMessagesOfOtherKinds() {
        for (var terminal = 0; terminal < 5; terminal++) {
            askTerminal();
        }
        var payment = UUID.randomUUID();
        append(payment, "1");
        for (var attempt = 0; attempt < UndeliveredMessages.FAILING_AFTER; attempt++) {
            outbox().readyPartitions().stream().flatMap(partition -> outbox().ready(partition, 100).stream()).toList()
                    .forEach(message -> outbox().postpone(message, clock.instant()));
        }

        assertEquals(6, outbox().failing(100).size());
        assertEquals(List.of("money:" + payment), outbox().failing(1).stream().map(UndeliveredMessages.Failing::stream).toList());
    }

    /** Without the key a posting made by hand is not found, and its payment never finishes. */
    @Test
    void aFailingPostingSaysWhatToBookByHand() {
        var transfer = UUID.randomUUID();
        inTransaction(() -> outbox().append(new OutboxIntent.ReleaseHold(transfer, AMOUNT, "demo-source", "release:" + transfer), COMMAND));
        var message = outbox().ready(outbox().readyPartitions().getFirst(), 1).getFirst();
        for (var attempt = 0; attempt < UndeliveredMessages.FAILING_AFTER; attempt++) {
            outbox().postpone(message, clock.instant());
        }

        assertEquals(LedgerPosting.releaseHold("release:" + transfer, transfer, AMOUNT, "demo-source"), outbox().failing(1).getFirst().posting());
    }

    private void askTerminal() {
        inTransaction(() -> outbox().append(new OutboxIntent.AcceptanceRequested(UUID.randomUUID(), "demo-terminal", AMOUNT,
                clock.instant().plus(Duration.ofMinutes(15))), COMMAND));
    }

    @Test
    void aLeaseBelongsToOneInstanceUntilItRunsOut() {
        var lease = Duration.ofSeconds(30);
        assertTrue(outbox().lease(7, "a", lease));
        assertTrue(outbox().lease(7, "a", lease));
        assertFalse(outbox().lease(7, "b", lease));
        outbox().release(7, "b");
        assertFalse(outbox().lease(7, "b", lease), "only its owner can release it");

        clock.advance(lease.plusSeconds(1));
        assertTrue(outbox().lease(7, "b", lease));
        outbox().release(7, "b");
        assertTrue(outbox().lease(7, "a", lease));
    }

    protected void append(UUID payment, String... keys) {
        inTransaction(() -> {
            for (var key : keys) {
                outbox().append(new OutboxIntent.CaptureHold(payment, AMOUNT, null, key), COMMAND);
            }
        });
    }

    protected static String key(OutboxMessage message) {
        return ((OutboxIntent.CaptureHold) message.intent()).key();
    }

    private List<OutboxMessage> messages(UUID payment, int limit) {
        return outbox().ready(partitionOf(payment), limit);
    }

    private List<String> ready(UUID payment, int limit) {
        return messages(payment, limit).stream().map(OutboxContract::key).toList();
    }

    private static int partitionOf(UUID payment) {
        return OutboxPort.partitionOf(new OutboxIntent.CaptureHold(payment, AMOUNT, null, "any").stream());
    }

    private static UUID inTheSamePartitionAs(UUID payment) {
        while (true) {
            var other = UUID.randomUUID();
            if (partitionOf(other) == partitionOf(payment)) {
                return other;
            }
        }
    }
}
