package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.time.Duration;

public final class PrepareIntent implements Command<PrepareIntent.Params, PaymentIntent> {
    public record Params(PrepareCommand request, boolean routeAvailable) {
    }

    private final Clock clock;
    private final Duration ttl;

    public PrepareIntent(Clock clock, Duration ttl) {
        this.clock = clock;
        this.ttl = ttl;
    }

    @Override
    public PaymentIntent run(Caller caller, Params params, UnitOfWork uow) {
        var request = params.request();
        var now = clock.instant();
        return uow.save(PaymentIntent.prepare(
                request.market(),
                request.callerId(),
                request.amount(),
                request.destination(),
                request.channel(),
                request.stamp(),
                params.routeAvailable(),
                now,
                now.plus(ttl)
        ));
    }
}
