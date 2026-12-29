package com.fintech.payments.adapter.web;

import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiErrorsTest {
    @Test
    void theLogSaysWhereItFailedAndNotForWhom() {
        var failure = new IllegalStateException("account 0001112223 is closed", new IllegalArgumentException("also 0001112223"));
        var logged = new StringWriter();

        new ApiErrors.Unexpected(failure).printStackTrace(new PrintWriter(logged));

        assertFalse(logged.toString().contains("0001112223"), logged::toString);
        assertTrue(logged.toString().contains("IllegalArgumentException") && logged.toString().contains("theLogSaysWhereItFailed"), logged::toString);
    }
}
