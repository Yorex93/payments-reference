package com.fintech.payments.roles;

import com.fintech.payments.inbound.app.AcceptIncomingCreditCommand;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.RejectIncomingCreditCommand;
import com.fintech.payments.inbound.app.RequestIncomingCreditReturnCommand;
import com.fintech.payments.inbound.app.port.AcceptIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RejectIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RequestIncomingCreditReturnUseCase;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.runtime.CorrelationContext;

import java.time.Duration;
import java.util.UUID;

/**
 * {@code payments-api}: prepare, confirm, and the merchant decisions (accept, reject,
 * return). It calls inbound use-case ports only. It does not normalise scheme callbacks
 * and it does not drain the outbox.
 */
public final class PaymentsApi {
    private final PrepareTransferUseCase prepareTransfer;
    private final InitiateTransferUseCase initiateTransfer;
    private final AcceptIncomingCreditUseCase acceptCredit;
    private final RejectIncomingCreditUseCase rejectCredit;
    private final RequestIncomingCreditReturnUseCase requestReturn;

    public PaymentsApi(
            PrepareTransferUseCase prepareTransfer,
            InitiateTransferUseCase initiateTransfer,
            AcceptIncomingCreditUseCase acceptCredit,
            RejectIncomingCreditUseCase rejectCredit,
            RequestIncomingCreditReturnUseCase requestReturn
    ) {
        this.prepareTransfer = prepareTransfer;
        this.initiateTransfer = initiateTransfer;
        this.acceptCredit = acceptCredit;
        this.rejectCredit = rejectCredit;
        this.requestReturn = requestReturn;
    }

    public PaymentIntent prepare(PrepareCommand command) {
        return CorrelationContext.call(correlationId(), () -> prepareTransfer.prepare(command));
    }

    public Transfer confirm(ConfirmCommand command) {
        return CorrelationContext.call(correlationId(), () -> initiateTransfer.initiate(command));
    }

    public Transfer confirm(ConfirmCommand command, Duration userWaitBudget) {
        return CorrelationContext.call(correlationId(), () -> initiateTransfer.initiate(command, userWaitBudget));
    }

    public Transfer awaitDetached(UUID transferId) {
        return initiateTransfer.awaitDetached(transferId);
    }

    private static String correlationId() {
        return CorrelationContext.bound() ? CorrelationContext.current() : UUID.randomUUID().toString();
    }

    public DecisionResult accept(UUID creditId, long expectedVersion, String actor) {
        return acceptCredit.accept(new AcceptIncomingCreditCommand(creditId, expectedVersion, actor));
    }

    public DecisionResult reject(UUID creditId, long expectedVersion, String reason) {
        return rejectCredit.reject(new RejectIncomingCreditCommand(creditId, expectedVersion, reason));
    }

    public DecisionResult requestReturn(UUID creditId, long expectedVersion, String reason) {
        return requestReturn.requestReturn(new RequestIncomingCreditReturnCommand(creditId, expectedVersion, reason));
    }
}
