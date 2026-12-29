package com.fintech.payments.runtime;

import com.fintech.payments.shared.CommandContext;

/** One attempt, as an interceptor sees it. {@code attempt} starts at 1. */
public record CommandCall(CommandContext context, int attempt, Object params) {
    /** Leaves out the parameters, which can hold account details. */
    @Override
    public String toString() {
        return context.name() + " attempt " + attempt + " id=" + context.commandId()
                + " by " + context.principal().reference() + " correlation=" + context.correlationId();
    }
}
