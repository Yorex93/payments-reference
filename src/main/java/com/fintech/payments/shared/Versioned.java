package com.fintech.payments.shared;

import java.util.UUID;

/** An aggregate root. {@code version} is its optimistic-lock token and starts at 0. */
public interface Versioned {
    UUID id();

    long version();
}
