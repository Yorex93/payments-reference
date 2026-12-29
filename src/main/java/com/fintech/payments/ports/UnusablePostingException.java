package com.fintech.payments.ports;

/** The ledger has something under a key of ours, and it is not what we book: somebody made or undid it by hand. */
public final class UnusablePostingException extends IllegalStateException {
    public UnusablePostingException(String key, String why) {
        super("the ledger has a posting for " + key + " that " + why);
    }
}
