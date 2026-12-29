package com.fintech.payments.providers.support;

import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.spi.ReceiveCommand;

/**
 * Copies a raw notification onto a {@code ReceiveCommand} once the adapter has accepted
 * the market and the address type. Kept here so each market adapter does not rebuild
 * the same field mapping, and so the mapping cannot drift from the command.
 */
public final class InboundMessages {
    private InboundMessages() {
    }

    public static ReceiveCommand toCommand(RawInboundMessage message) {
        return new ReceiveCommand(
                message.market(),
                message.method(),
                message.provider(),
                message.providerRef(),
                message.amount(),
                message.payer(),
                message.destinationAccountRef(),
                message.stamp(),
                message.receivedAt()
        );
    }
}
