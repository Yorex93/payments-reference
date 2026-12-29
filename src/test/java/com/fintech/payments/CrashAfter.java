package com.fintech.payments;

import com.fintech.payments.runtime.CommandCall;
import com.fintech.payments.runtime.CommandInterceptor;

import java.util.function.Supplier;

/** Stops the process, as far as the flow can tell, right after a named command has committed. */
final class CrashAfter implements CommandInterceptor {
    private volatile String command;

    void after(String name) {
        command = name;
    }

    @Override
    public <R> R around(CommandCall call, Supplier<R> next) {
        var result = next.get();
        if (call.context().name().equals(command)) {
            command = null;
            throw new Crash();
        }
        return result;
    }

    static final class Crash extends Error {
    }
}
