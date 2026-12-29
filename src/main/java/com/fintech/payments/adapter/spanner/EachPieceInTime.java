package com.fintech.payments.adapter.spanner;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ForwardingClientCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

import java.time.Duration;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Limits the wait for each piece of a query's answer, and not the whole answer: a scan may take
 * minutes while its rows are worked on, but a silent database has to fail it soon. The Spanner client
 * has a setting for this and ignores it, and its deadline would end every scan that takes longer.
 */
final class EachPieceInTime implements ClientInterceptor {
    private static final ScheduledExecutorService TIMER = timer();

    private final Duration limit;
    private final ScheduledExecutorService timer;
    private final LongSupplier nanoTime;

    EachPieceInTime(Duration limit) {
        this(limit, TIMER, System::nanoTime);
    }

    EachPieceInTime(Duration limit, ScheduledExecutorService timer, LongSupplier nanoTime) {
        this.limit = limit;
        this.timer = timer;
        this.nanoTime = nanoTime;
    }

    static ScheduledThreadPoolExecutor timer() {
        var timer = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().name("spanner-answers").daemon().factory());
        timer.setRemoveOnCancelPolicy(true); // or every finished call stays in memory until its limit
        return timer;
    }

    @Override
    public <Q, A> ClientCall<Q, A> interceptCall(MethodDescriptor<Q, A> method, CallOptions options, Channel next) {
        return method.getType().serverSendsOneMessage()
                ? next.newCall(method, options)
                : new Watched<>(next.newCall(method, options.withDeadline(null)), limit.toNanos());
    }

    private final class Watched<Q, A> extends ForwardingClientCall.SimpleForwardingClientCall<Q, A> {
        private final long nanos;
        /** Pieces asked for and not here yet. While there are none, we are the slow side. */
        private final AtomicLong awaited = new AtomicLong();
        private volatile long waitingSince = nanoTime.getAsLong();
        private volatile boolean late;
        private volatile boolean closed;
        private volatile Future<?> nextCheck;

        private Watched(ClientCall<Q, A> call, long nanos) {
            super(call);
            this.nanos = nanos;
        }

        @Override
        public void start(Listener<A> listener, Metadata headers) {
            super.start(new ForwardingClientCallListener.SimpleForwardingClientCallListener<>(listener) {
                @Override
                public void onMessage(A piece) {
                    awaited.decrementAndGet();
                    waitingSince = nanoTime.getAsLong();
                    super.onMessage(piece);
                }

                @Override
                public void onClose(Status status, Metadata trailers) {
                    closed = true;
                    stopChecking();
                    super.onClose(late ? Status.DEADLINE_EXCEEDED.withDescription("the database stopped answering") : status, trailers);
                }
            }, headers);
            waitingSince = nanoTime.getAsLong();
            checkIn(nanos);
        }

        @Override
        public void request(int pieces) {
            if (awaited.get() <= 0) {
                waitingSince = nanoTime.getAsLong(); // first, or a check in between blames the database for our own pause
            }
            awaited.addAndGet(pieces);
            super.request(pieces);
        }

        private void checkIn(long left) {
            nextCheck = timer.schedule(this::check, left, TimeUnit.NANOSECONDS);
            if (closed) {
                stopChecking(); // it ended while this was being set, or at once
            }
        }

        private void stopChecking() {
            var next = nextCheck;
            if (next != null) {
                next.cancel(false);
            }
        }

        private void check() {
            if (closed) {
                return;
            }
            var left = awaited.get() > 0 ? nanos - (nanoTime.getAsLong() - waitingSince) : nanos;
            if (left > 0) {
                checkIn(left);
                return;
            }
            late = true;
            cancel("no answer in time", null);
        }
    }
}
