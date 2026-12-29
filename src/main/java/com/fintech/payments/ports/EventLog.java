package com.fintech.payments.ports;

import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.DomainEvent;

/**
 * The permanent record of what happened, written in the same transaction as the state it
 * describes. Other systems read it as a stream afterwards; nothing here delivers it.
 */
public interface EventLog {
    void append(DomainEvent event, CommandContext command);
}
