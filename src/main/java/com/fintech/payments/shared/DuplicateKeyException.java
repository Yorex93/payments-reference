package com.fintech.payments.shared;

/**
 * A unique key was taken by someone else between the lookup and the insert. Like a version
 * conflict, deciding again from current state resolves it: the lookup now finds the row.
 */
public final class DuplicateKeyException extends IllegalStateException {
    public DuplicateKeyException(String message) {
        super(message);
    }
}
