package com.fintech.payments.outbound.app.command;

import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.PaymentActivity;
import com.fintech.payments.shared.TransferProfile;

import java.util.List;

/** Read-model updates for a transfer's new state. */
public final class OutboundProjections {
    private OutboundProjections() {
    }

    static List<OutboxIntent> of(Transfer transfer) {
        return List.of(
                new OutboxIntent.Project(new PaymentActivity(
                        transfer.id(),
                        "OUTBOUND",
                        transfer.market(),
                        transfer.state().name(),
                        transfer.amount(),
                        transfer.version(),
                        transfer.updatedAt()
                )),
                new OutboxIntent.ProjectCustomer(customerPayment(transfer)));
    }

    /** What the customer sees of a transfer. The drift repair compares the read model with the same facts. */
    public static CustomerPaymentSnapshot customerPayment(Transfer transfer) {
        return new CustomerPaymentSnapshot(transfer.id(), "DEBIT", transfer.sourceAccountId(),
                transfer.profile() == TransferProfile.INTERNAL ? "INTERNAL_TRANSFER" : "TRANSFER", transfer.state().name(),
                transfer.amount(), transfer.market(), transfer.version(), transfer.createdAt(), transfer.updatedAt());
    }
}
