package com.fintech.payments.runtime;

import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.shared.ProviderOutcome;

import java.time.Duration;
import java.util.Locale;
import java.util.function.Supplier;

/** Hears how each call to something outside went and how long it took, so a slow dependency can be named. */
@FunctionalInterface
public interface OutsideCalls {
    OutsideCalls UNWATCHED = (_, _, _, _) -> { };

    /** @param outcome one of a few fixed words, never an id */
    void ended(String system, String operation, String outcome, Duration took);

    default <T> T watch(String system, String operation, Supplier<T> call) {
        var began = System.nanoTime();
        var outcome = "error";
        try {
            var answer = call.get();
            outcome = answer instanceof ProviderOutcome said ? said.getClass().getSimpleName().toLowerCase(Locale.ROOT) : "ok";
            return answer;
        } catch (FundsRefusedException refused) {
            outcome = "refused";
            throw refused;
        } catch (ProviderTimeoutException late) {
            outcome = "timeout";
            throw late;
        } finally {
            ended(system, operation, outcome, Duration.ofNanos(System.nanoTime() - began));
        }
    }
}
