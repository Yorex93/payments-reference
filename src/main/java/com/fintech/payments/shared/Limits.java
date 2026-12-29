package com.fintech.payments.shared;

/**
 * How long text from outside may be, in characters. These are the sizes of the columns, and a
 * test compares the two: text that passed here but did not fit its column could never be saved.
 */
public final class Limits {
    /** Ids, account references, and references from other systems. */
    public static final int IDENTIFIER = 128;
    public static final int REASON = 256;
    /** Names of providers and methods. */
    public static final int CODE = 64;
    public static final int CHANNEL = 32;

    private Limits() {
    }

    /** For text whose sender can correct it. */
    public static String require(String value, String name, int longest) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        if (value.length() > longest) {
            throw new IllegalArgumentException(name + " is longer than " + longest + " characters");
        }
        return value;
    }

    /** For text about something that has happened already, where refusing it would lose the fact. */
    public static String shorten(String value, int longest) {
        return value.codePointCount(0, value.length()) <= longest ? value : value.substring(0, value.offsetByCodePoints(0, longest));
    }
}
