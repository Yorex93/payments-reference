package com.fintech.payments;

import com.fintech.payments.runtime.CommandCall;
import com.fintech.payments.runtime.CommandInterceptor;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** A worker that stops for a while beside one command. */
final class Pause implements CommandInterceptor {
    volatile String before;
    volatile String after;
    volatile Runnable meanwhile = () -> { };

    @Override
    public <R> R around(CommandCall call, Supplier<R> next) {
        var name = call.context().name();
        if (name.equals(before)) {
            before = null;
            CompletableFuture.runAsync(meanwhile).join();
        }
        var result = next.get();
        if (name.equals(after)) {
            after = null;
            CompletableFuture.runAsync(meanwhile).join();
        }
        return result;
    }
}
