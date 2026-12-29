package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.app.command.PrepareIntent;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.RefusedRequestException;

import java.time.Clock;
import java.time.Duration;

/** Plain-Java prepare use case. The checks run first; saving the quote is the only write. */
public final class PrepareTransferService implements PrepareTransferUseCase {
    private final Commands commands;
    private final OutboundRouting routing;
    private final PrepareIntent prepareIntent;

    public PrepareTransferService(Commands commands, OutboundRouting routing, Clock clock, Duration intentTtl) {
        this.commands = commands;
        this.routing = routing;
        this.prepareIntent = new PrepareIntent(clock, intentTtl);
    }

    @Override
    public PaymentIntent prepare(PrepareCommand command) {
        validate(command);
        var params = new PrepareIntent.Params(command, routing.available(command));
        return commands.run(prepareIntent, params, Commands.caller(new Principal.ApiClient(command.callerId())));
    }

    private static void validate(PrepareCommand command) {
        if (command.amount().amountMinor() <= 0) {
            throw new RefusedRequestException("amount must be positive");
        }
        if (command.amount().currency() != command.market().currency()) {
            throw new RefusedRequestException("amount currency does not match the market");
        }
        if (command.destination().market() != command.market()) {
            throw new RefusedRequestException("destination does not belong to the market");
        }
        if (command.stamp().market() != command.market()) {
            throw new RefusedRequestException("config stamp does not match the market");
        }
    }
}
