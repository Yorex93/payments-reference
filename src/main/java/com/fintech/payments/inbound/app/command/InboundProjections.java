package com.fintech.payments.inbound.app.command;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.PaymentActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Read-model updates for a credit's new state. */
public final class InboundProjections {
    private InboundProjections() {
    }

    static List<OutboxIntent> of(IncomingCredit credit) {
        var intents = new ArrayList<OutboxIntent>();
        intents.add(new OutboxIntent.Project(new PaymentActivity(
                credit.id(),
                "INBOUND",
                credit.market(),
                credit.state().name(),
                credit.amount(),
                credit.version(),
                credit.updatedAt()
        )));
        customerPayments(credit).forEach(snapshot -> intents.add(new OutboxIntent.ProjectCustomer(snapshot)));
        return List.copyOf(intents);
    }

    static List<OutboxIntent> of(InternalCredit credit) {
        return List.of(
                new OutboxIntent.Project(new PaymentActivity(
                        credit.id(), "INTERNAL", credit.market(), "CREDITED", credit.amount(), 1, credit.creditedAt())),
                new OutboxIntent.ProjectCustomer(customerPayment(credit)));
    }

    /** What the customer sees of a credit. The drift repair compares the read model with the same facts. */
    public static List<CustomerPaymentSnapshot> customerPayments(IncomingCredit credit) {
        var received = customerPayment(credit, credit.id(), "CREDIT", "INCOMING_CREDIT", credit.state().name());
        // The return is its own customer-visible leg: money leaving the account.
        return credit.creditReturn() == null ? List.of(received) : List.of(received, customerPayment(
                credit, credit.creditReturn().id(), "DEBIT", "CREDIT_RETURN", credit.creditReturn().state().name()));
    }

    /** Both legs of a book transfer share the transfer's id and differ only on leg. */
    public static CustomerPaymentSnapshot customerPayment(InternalCredit credit) {
        return new CustomerPaymentSnapshot(credit.sourceTransferId(), "CREDIT", credit.destinationAccountRef(), "INTERNAL_TRANSFER",
                "COMPLETED", credit.amount(), credit.market(), 1, credit.creditedAt(), credit.creditedAt());
    }

    private static CustomerPaymentSnapshot customerPayment(IncomingCredit credit, UUID id, String leg, String source, String state) {
        var account = credit.beneficiaryAccountId() == null ? credit.destinationAccountRef() : credit.beneficiaryAccountId();
        return new CustomerPaymentSnapshot(id, leg, account, source, state,
                credit.amount(), credit.market(), credit.version(), credit.createdAt(), credit.updatedAt());
    }
}
