package com.fintech.payments.roles;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.InternalCreditPort;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.OutboxMessage;
import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.projection.CustomerPaymentProjector;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Principal;

import java.time.Clock;
import java.util.function.Consumer;

/**
 * Interprets outbox intents into port calls. This is the only place a
 * {@code CaptureHold} becomes {@code ledger.captureHold}, so a new money movement has
 * to be added as an intent and a case here rather than as a direct ledger call from an
 * aggregate. Each case passes the intent's own idempotency key through.
 */
public final class IntentDelivery implements Consumer<OutboxMessage> {
    private static final System.Logger LOG = System.getLogger(IntentDelivery.class.getName());

    private final CoreBankingPort ledger;
    private final UnifiedReadModelProjection readModel;
    private final CustomerPaymentProjector customerPayments;
    private final PosTerminalPort terminals;
    private final InternalCreditPort internalCredits;
    private final Clock clock;

    public IntentDelivery(
            CoreBankingPort ledger,
            UnifiedReadModelProjection readModel,
            CustomerPaymentProjector customerPayments,
            PosTerminalPort terminals,
            InternalCreditPort internalCredits,
            Clock clock
    ) {
        this.ledger = ledger;
        this.readModel = readModel;
        this.customerPayments = customerPayments;
        this.terminals = terminals;
        this.internalCredits = internalCredits;
        this.clock = clock;
    }

    @Override
    public void accept(OutboxMessage message) {
        switch (message.intent()) {
            case OutboxIntent.CaptureHold capture -> ledger.captureHold(
                    capture.key(), capture.transferId(), capture.amount(), capture.beneficiaryAccount());
            case OutboxIntent.ReleaseHold release -> ledger.releaseHold(
                    release.key(), release.transferId(), release.amount(), release.sourceAccount());
            case OutboxIntent.PostCredit credit ->
                    ledger.postInboundCredit(credit.key(), credit.creditId(), credit.amount(), credit.accountRef());
            case OutboxIntent.Escrow escrow -> ledger.escrow(escrow.key(), escrow.creditId(), escrow.amount());
            case OutboxIntent.Settle settle -> ledger.settle(settle.key(), settle.creditId(), settle.amount(), settle.merchantAccount());
            case OutboxIntent.Refund refund -> ledger.refund(refund.key(), refund.transferId(), refund.amount(), refund.account());
            case OutboxIntent.ReturnPayoutChanged changed -> internalCredits.payoutChanged(changed, relayFor(message));
            case OutboxIntent.ReverseWriteOff loss -> ledger.reverseWriteOff(loss.key(), loss.transferId(), loss.amount());
            case OutboxIntent.WriteOff loss -> ledger.writeOff(loss.key(), loss.transferId(), loss.amount());
            case OutboxIntent.SendReturn sent -> ledger.sendReturn(sent.key(), sent.creditId(), sent.amount());
            case OutboxIntent.ReverseSendReturn back -> ledger.reverseSendReturn(back.key(), back.creditId(), back.amount());
            case OutboxIntent.RecordInternalCredit record -> internalCredits.record(record.notice(), relayFor(message));
            case OutboxIntent.Project project -> readModel.upsert(project.activity());
            case OutboxIntent.ProjectCustomer customer -> customerPayments.project(customer.snapshot());
            case OutboxIntent.AcceptanceRequested requested -> ask(requested);
        }
    }

    /** After the deadline the money goes back to the payer, so there is nothing left to accept. */
    private void ask(OutboxIntent.AcceptanceRequested requested) {
        if (clock.instant().isBefore(requested.deadline())) {
            terminals.notifyAcceptanceRequested(requested.creditId(), requested.terminalRef(), requested.amount(), requested.deadline());
        } else {
            LOG.log(System.Logger.Level.WARNING, () -> "nobody was asked to accept credit " + requested.creditId() + " before its deadline");
        }
    }

    private static Caller relayFor(OutboxMessage message) {
        return new Caller(new Principal.SystemJob("relay"), message.command().correlationId(), message.command().commandId());
    }
}
