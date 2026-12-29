package com.fintech.payments;

import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Providers write what they like. It must still fit where it is stored, or the outcome could never be saved. */
class ProviderOutcomeTest {
    @Test
    void aLongReasonIsCutToWhatTheDatabaseHolds() {
        assertEquals("x".repeat(256), new ProviderOutcome.Failed(false, "x".repeat(300)).reason());
        assertEquals("x".repeat(256), new ProviderOutcome.Unknown("x".repeat(300)).reason());
        assertEquals("x".repeat(256), new ProviderOutcome.Unknown("x".repeat(256)).reason());
    }

    @Test
    void aCharacterIsNeverCutInHalf() {
        assertEquals("x".repeat(255) + "\uD83D\uDCB8", new ProviderOutcome.Unknown("x".repeat(255) + "\uD83D\uDCB8more").reason());
    }
}
