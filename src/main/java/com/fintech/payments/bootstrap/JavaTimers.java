package com.fintech.payments.bootstrap;

/**
 * In Java 25 before 25.0.3 a cancelled timeout can disturb the queue of timers, and others then fire
 * many seconds late (JDK-8370887). Every provider call sets and cancels one, and leases, deadlines,
 * and retries depend on the rest. No payment goes wrong, but everything becomes slow and late.
 */
public final class JavaTimers {
    private static final System.Logger LOG = System.getLogger(JavaTimers.class.getName());
    private static final Runtime.Version REPAIRED = Runtime.Version.parse("25.0.3");

    private JavaTimers() {
    }

    public static boolean onTime(Runtime.Version version) {
        return version.compareToIgnoreOptional(REPAIRED) >= 0;
    }

    static void warnIfLate() {
        if (!onTime(Runtime.version())) {
            LOG.log(System.Logger.Level.ERROR, "Java " + Runtime.version() + " fires timers many seconds late under load. Use "
                    + REPAIRED + " or later");
        }
    }
}
