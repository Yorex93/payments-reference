package com.fintech.payments.shared;

/**
 * The database did not say whether a commit happened, for example because the answer timed
 * out. A {@code TransactionRunner} throws this only when it cannot tell; a commit known to
 * have failed keeps its own exception.
 */
public final class CommitUnknownException extends RuntimeException {
    public CommitUnknownException(String message, Throwable cause) {
        super(message, cause);
    }
}
