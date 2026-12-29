package com.fintech.payments;

import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.ProviderBulkhead;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each bank allows a different number of calls at once. */
class ProviderLimitTest {
    @Test
    void aProviderCanHaveItsOwnLimit() {
        var bulkhead = new ProviderBulkhead(32, Duration.ofMillis(10), Map.of("small-bank", 2));

        assertEquals(2, bulkhead.availablePermits("small-bank"));
        assertEquals(32, bulkhead.availablePermits("other-bank"));
    }

    @Test
    void refusedCallsAreCounted() {
        var bulkhead = new ProviderBulkhead(1, Duration.ofMillis(10), Map.of());

        bulkhead.call("bank", () -> assertThrows(RuntimeException.class, () -> bulkhead.call("bank", () -> "too many")));

        assertEquals(1, bulkhead.refused());
    }

    /** Thousands of payments may be due at one hanging provider, and the workers that ask are shared. */
    @Test
    void afterOneQuestionWaitedInVainTheOthersDoNot() {
        var bulkhead = new ProviderBulkhead(4, Duration.ofMillis(300), Map.of());

        bulkhead.query("hanging", () -> {
            assertThrows(RuntimeException.class, () -> bulkhead.query("hanging", () -> "waits"));
            assertTimeout(Duration.ofMillis(200), () -> {
                for (var question = 0; question < 1_000; question++) {
                    assertThrows(RuntimeException.class, () -> bulkhead.query("hanging", () -> "refused at once"));
                }
            });
            assertEquals("fine", bulkhead.query("healthy", () -> "fine"));
            return null;
        });
        assertEquals("answers", bulkhead.query("hanging", () -> "answers"), "a free slot is always used");
    }

    @Test
    void aLimitForAnUnknownProviderIsAMistake() {
        var builder = PaymentsComposition.builder()
                .provider(new SyncNipProvider("demo-ng-nip"))
                .providerLimits(Map.of("demo-ng-npi", 10));

        var failure = assertThrows(IllegalArgumentException.class, builder::build);
        assertTrue(failure.getMessage().contains("demo-ng-npi"));
    }
}
