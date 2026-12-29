package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.QuoteNotUsableException;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.PaymentIntentState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.IdempotencyKeyReusedException;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.RefusedRequestException;

import java.time.Clock;
import java.util.Optional;

/** Turns a quote into a transfer, once per caller and idempotency key, and uses up the quote. */
public final class CreateTransfer implements Command<ConfirmCommand, CreateTransfer.Result> {
    /** {@code created} is false for a replay, which must not start the flow a second time. */
    public record Result(Transfer transfer, boolean created) {
    }

    private final PaymentIntentRepository intents;
    private final TransferRepository transfers;
    private final Clock clock;

    public CreateTransfer(PaymentIntentRepository intents, TransferRepository transfers, Clock clock) {
        this.intents = intents;
        this.transfers = transfers;
        this.clock = clock;
    }

    @Override
    public Result run(Caller caller, ConfirmCommand request, UnitOfWork uow) {
        // Read the intent before looking for a replay. If a confirm with this key commits in
        // between, the lookup finds it; the other order would report a used quote instead.
        var found = intents.find(request.intentId());
        var existing = transfers.findByIdempotency(request.callerId(), request.idempotencyKey());
        if (existing.isPresent()) {
            requireSamePayment(existing.get(), request, found);
            return new Result(existing.get(), false);
        }
        var intent = found.orElseThrow(() -> new NotFoundException("unknown payment intent " + request.intentId()));
        if (intent.state() != PaymentIntentState.PREPARED) {
            throw new QuoteNotUsableException("payment intent is " + intent.state());
        }
        if (intent.market() != request.market()) {
            throw new RefusedRequestException("confirm market does not match the prepared intent");
        }
        if (!intent.callerId().equals(request.callerId())) {
            throw new RefusedRequestException("confirm caller does not match the prepared intent");
        }
        var now = clock.instant();
        if (intent.overdue(now)) {
            throw new QuoteNotUsableException("payment intent has expired");
        }
        var transfer = uow.save(Transfer.receive(
                intent.id(),
                request.callerId(),
                request.idempotencyKey(),
                request.market(),
                intent.channel(),
                request.profile(),
                intent.amount(),
                intent.destination(),
                request.sourceAccountId(),
                intent.stamp(),
                now
        ).then(received -> received.validate(now)));
        uow.save(intent.confirm(transfer.id(), now));
        return new Result(transfer, true);
    }

    /**
     * A repeat may come with a new quote, as a repeated return does, so the payments are compared
     * and not the quotes. A quote that is gone cannot be compared, and its transfer is the answer.
     */
    private static void requireSamePayment(Transfer transfer, ConfirmCommand request, Optional<PaymentIntent> quote) {
        var same = transfer.market() == request.market()
                && transfer.profile() == request.profile()
                && transfer.sourceAccountId().equals(request.sourceAccountId())
                && quote.map(intent -> intent.amount().equals(transfer.amount())
                        && intent.destination().equals(transfer.destination())).orElse(true);
        if (!same) {
            throw new IdempotencyKeyReusedException();
        }
    }
}
