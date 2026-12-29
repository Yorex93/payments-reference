package com.fintech.payments.shared;

/** Some rows were skipped because this release cannot read them. All the others were handed over. */
public final class UnreadableRowsException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public UnreadableRowsException(int rows, RuntimeException first) {
        super(rows + " rows cannot be read by this release", first);
    }

    /** Does every step, even if one before it skipped rows, and then says so. Any other failure ends it at once. */
    public static void afterAll(Runnable... steps) {
        UnreadableRowsException skipped = null;
        for (var step : steps) {
            try {
                step.run();
            } catch (UnreadableRowsException failure) {
                if (skipped == null) {
                    skipped = failure;
                } else {
                    skipped.addSuppressed(failure);
                }
            }
        }
        if (skipped != null) {
            throw skipped;
        }
    }
}
