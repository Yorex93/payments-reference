package com.fintech.payments.runtime;

import java.util.function.Supplier;

/** Logs each attempt with its duration. Conflicts are normal in small numbers; watch for a rise. */
public final class CommandLogging implements CommandInterceptor {
    private static final System.Logger LOG = System.getLogger(CommandLogging.class.getName());

    @Override
    public <R> R around(CommandCall call, Supplier<R> next) {
        var started = System.nanoTime();
        try {
            var result = next.get();
            LOG.log(System.Logger.Level.DEBUG, () -> call + " succeeded in " + millisSince(started) + "ms");
            return result;
        } catch (RuntimeException failure) {
            var level = Commands.retriable(failure) ? System.Logger.Level.INFO : System.Logger.Level.WARNING;
            // The type only: a message may quote what the customer sent. The caller gets the whole exception.
            LOG.log(level, () -> call + " failed in " + millisSince(started) + "ms: " + failure.getClass().getSimpleName());
            throw failure;
        }
    }

    private static long millisSince(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
