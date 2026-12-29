package com.fintech.payments.bootstrap;

import com.fintech.payments.runtime.CommandCall;
import com.fintech.payments.runtime.CommandInterceptor;
import com.fintech.payments.runtime.Commands;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import java.util.function.Supplier;

/**
 * Reports each command attempt as a Micrometer observation, which becomes a timer and a
 * trace span when the application has handlers for them.
 */
public final class CommandObservations implements CommandInterceptor {
    private final ObservationRegistry registry;

    public CommandObservations(ObservationRegistry registry) {
        this.registry = registry;
    }

    @Override
    public <R> R around(CommandCall call, Supplier<R> next) {
        var observation = Observation.createNotStarted("payments.command", registry)
                .lowCardinalityKeyValue("command", call.context().name())
                .lowCardinalityKeyValue("principal.kind", call.context().principal().kind())
                .highCardinalityKeyValue("command.id", call.context().commandId().toString())
                .start();
        try (var ignored = observation.openScope()) {
            var result = next.get();
            observation.lowCardinalityKeyValue("outcome", "success");
            return result;
        } catch (RuntimeException failure) {
            observation.lowCardinalityKeyValue("outcome", Commands.retriable(failure) ? "conflict" : "failure");
            observation.error(failure);
            throw failure;
        } finally {
            observation.stop();
        }
    }
}
