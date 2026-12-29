package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;

import java.time.Clock;
import java.util.UUID;

public final class ExpireIntent implements Command<UUID, PaymentIntent> {
    private final PaymentIntentRepository intents;
    private final Clock clock;

    public ExpireIntent(PaymentIntentRepository intents, Clock clock) {
        this.intents = intents;
        this.clock = clock;
    }

    @Override
    public PaymentIntent run(Caller caller, UUID intentId, UnitOfWork uow) {
        var intent = intents.get(intentId);
        var now = clock.instant();
        return intent.overdue(now) ? uow.save(intent.expire(now)) : intent;
    }
}
