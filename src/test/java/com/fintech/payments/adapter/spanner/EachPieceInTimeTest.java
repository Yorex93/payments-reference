package com.fintech.payments.adapter.spanner;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The clock and the timer are driven by hand, so each order of events can be tried. */
class EachPieceInTimeTest {
    private static final long LIMIT = Duration.ofMinutes(1).toNanos();

    private final ScheduledThreadPoolExecutor timer = EachPieceInTime.timer();
    private final Database database = new Database();
    private long now;

    @AfterEach
    void stopTheTimer() {
        timer.shutdownNow();
    }

    @Test
    void aFinishedCallLeavesNoTimerBehind() {
        started(() -> now);
        assertEquals(1, timer.getQueue().size());

        database.answers.onClose(Status.OK, new Metadata());

        assertEquals(0, timer.getQueue().size(), "it keeps the whole call in memory until the limit");
    }

    /** Nobody listens at that address, so the call is over before it has begun. */
    @Test
    void aCallThatIsRefusedAtOnceLeavesNoTimerBehind() {
        database.refuses = true;

        started(() -> now);

        assertEquals(0, timer.getQueue().size());
    }

    @Test
    void aDatabaseThatOwesAPieceForTooLongIsCancelled() {
        var call = started(() -> now);
        call.request(1);

        now += LIMIT;
        check();

        assertTrue(database.cancelled);
    }

    /** We were busy with the last piece for longer than the limit. The check comes just as we ask for the next. */
    @Test
    void aSlowReaderIsNotTakenForASilentDatabase() {
        var asking = new boolean[1];
        var call = started(() -> {
            if (asking[0]) {
                asking[0] = false;
                check();
            }
            return now;
        });
        now += 2 * LIMIT;
        asking[0] = true;

        call.request(1);

        assertFalse(asking[0], "the check did not run");
        assertFalse(database.cancelled);
    }

    private void check() {
        var due = timer.getQueue().peek();
        timer.getQueue().remove(due);
        ((Runnable) due).run();
    }

    private ClientCall<String, String> started(LongSupplier clock) {
        var none = new MethodDescriptor.Marshaller<String>() {
            @Override
            public InputStream stream(String value) {
                return InputStream.nullInputStream();
            }

            @Override
            public String parse(InputStream stream) {
                return "";
            }
        };
        var method = MethodDescriptor.newBuilder(none, none)
                .setType(MethodDescriptor.MethodType.SERVER_STREAMING).setFullMethodName("demo/query").build();
        var call = new EachPieceInTime(Duration.ofNanos(LIMIT), timer, clock).interceptCall(method, CallOptions.DEFAULT, new Channel() {
            @Override
            @SuppressWarnings("unchecked")
            public <Q, A> ClientCall<Q, A> newCall(MethodDescriptor<Q, A> ignored, CallOptions options) {
                return (ClientCall<Q, A>) database;
            }

            @Override
            public String authority() {
                return "demo";
            }
        });
        call.start(new ClientCall.Listener<>() {
        }, new Metadata());
        return call;
    }

    private static final class Database extends ClientCall<String, String> {
        private Listener<String> answers;
        private boolean cancelled;
        private boolean refuses;

        @Override
        public void start(Listener<String> listener, Metadata headers) {
            answers = listener;
            if (refuses) {
                listener.onClose(Status.UNAVAILABLE, headers);
            }
        }

        @Override
        public void request(int pieces) {
            // it answers when the test says so
        }

        @Override
        public void cancel(String message, Throwable cause) {
            cancelled = true;
        }

        @Override
        public void halfClose() {
            // nothing to send
        }

        @Override
        public void sendMessage(String message) {
            // nothing to send
        }
    }
}
