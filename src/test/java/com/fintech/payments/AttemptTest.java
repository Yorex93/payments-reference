package com.fintech.payments;

import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Money that was paid stays paid until a person says otherwise, whatever a caller of the domain asks for. */
class AttemptTest {
    @ParameterizedTest
    @CsvSource({
            "SENDING,   ACCEPTED SUCCEEDED FAILED UNKNOWN",
            "ACCEPTED,  ACCEPTED SUCCEEDED FAILED UNKNOWN",
            "UNKNOWN,   ACCEPTED SUCCEEDED FAILED UNKNOWN",
            "FAILED,    SUCCEEDED UNKNOWN DISPUTED",
            "DISPUTED,  SUCCEEDED FAILED",
            "SUCCEEDED, DISPUTED"
    })
    void onlyTheseStatesMayFollow(AttemptState from, String allowed) {
        var legal = EnumSet.noneOf(AttemptState.class);
        Arrays.stream(allowed.split(" ")).filter(name -> !name.isBlank()).map(AttemptState::valueOf).forEach(legal::add);
        var attempt = new Attempt(UUID.randomUUID(), 1, "demo-provider", from, null, null, Instant.EPOCH, Instant.EPOCH);

        for (var next : AttemptState.values()) {
            if (legal.contains(next)) {
                assertDoesNotThrow(() -> attempt.withOutcome(next, new ProviderOutcome.Unknown("DEMO"), null, Instant.EPOCH));
            } else {
                assertThrows(IllegalStateException.class,
                        () -> attempt.withOutcome(next, new ProviderOutcome.Unknown("DEMO"), null, Instant.EPOCH), from + " to " + next);
            }
        }
    }
}
