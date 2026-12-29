package com.fintech.payments;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fintech.payments.bootstrap.JavaTimers;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JavaTimersTest {
    @ParameterizedTest
    @CsvSource({"25,false", "25.0.1,false", "25.0.2+10,false", "25.0.3,true", "25.0.5.1+2,true", "26,true"})
    void timersAreOnTimeOnlyFromTheRepairedReleaseOn(String version, boolean onTime) {
        assertEquals(onTime, JavaTimers.onTime(Runtime.Version.parse(version)));
    }
}
