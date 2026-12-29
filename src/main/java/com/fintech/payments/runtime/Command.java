package com.fintech.payments.runtime;

import com.fintech.payments.shared.Caller;

/**
 * One consistency point. {@code run} reads and decides, and registers what to save on the
 * unit of work; {@link Commands} commits it afterwards. It may run more than once, so it
 * must not write anywhere else, call a provider, or call the ledger. Keep no mutable fields.
 * {@code caller} says who asked and in which flow.
 */
@FunctionalInterface
public interface Command<P, R> {
    R run(Caller caller, P params, UnitOfWork uow);

    /** Stored with every event, so it must mean something. A lambda has no usable name; see {@link #named}. */
    default String name() {
        var type = getClass();
        if (type.isHidden() || type.isAnonymousClass()) {
            throw new IllegalStateException("a command without a class name needs Command.named");
        }
        return type.getSimpleName();
    }

    default CommandOptions options() {
        return CommandOptions.DEFAULT;
    }

    /** Names a command written as a lambda. */
    static <P, R> Command<P, R> named(String name, Command<P, R> command) {
        return new Command<>() {
            @Override
            public R run(Caller caller, P params, UnitOfWork uow) {
                return command.run(caller, params, uow);
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public CommandOptions options() {
                return command.options();
            }
        };
    }
}
