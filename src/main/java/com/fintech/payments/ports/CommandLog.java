package com.fintech.payments.ports;

import com.fintech.payments.shared.CommandContext;

import java.util.UUID;

/**
 * One row per committed command, written in the command's own transaction. It is the audit
 * record of what ran, and it answers whether an unclear commit really happened.
 */
public interface CommandLog {
    void record(CommandContext command);

    boolean committed(UUID commandId);
}
