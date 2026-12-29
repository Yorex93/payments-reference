package com.fintech.payments.adapter.spanner;

import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.ports.JobPositions;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.ports.ProviderSwitches;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.google.cloud.spanner.DatabaseClient;

import java.time.Clock;

/** Creates every store on one database. They share its transactions, so they commit together. */
public final class SpannerStores {
    private final SpannerTransactions transactions;
    private final EventLog events;
    private final ProviderMessageLog providerMessages;
    private final ProviderSwitches providerSwitches;
    private final Clock clock;

    public SpannerStores(DatabaseClient database, Clock clock) {
        this.transactions = new SpannerTransactions(database);
        this.events = new SpannerEventLog(transactions);
        this.providerMessages = new SpannerProviderMessageLog(database, clock);
        this.providerSwitches = new SpannerProviderSwitches(database);
        this.clock = clock;
    }

    public TransactionRunner transactions() {
        return transactions;
    }

    public PaymentIntentRepository intents() {
        return new SpannerPaymentIntentRepository(transactions, events);
    }

    public TransferRepository transfers() {
        return new SpannerTransferRepository(transactions, events);
    }

    public IncomingCreditRepository credits() {
        return new SpannerIncomingCreditRepository(transactions, events);
    }

    public InternalCreditRepository internalCredits() {
        return new SpannerInternalCreditRepository(transactions, events);
    }

    public OutboxPort outbox() {
        return new SpannerOutbox(transactions, clock);
    }

    public ProviderMessageLog providerMessages() {
        return providerMessages;
    }

    public ProviderSwitches providerSwitches() {
        return providerSwitches;
    }

    public LedgerDifferences ledgerDifferences() {
        return new SpannerLedgerDifferences(transactions, clock);
    }

    public JobPositions jobPositions() {
        return new SpannerJobPositions(transactions, clock);
    }

    public CommandLog commandLog() {
        return new SpannerCommandLog(transactions);
    }

    public CustomerPaymentStore customerPayments() {
        return new SpannerCustomerPaymentStore(transactions);
    }

    public UnifiedReadModelProjection readModel() {
        return new SpannerReadModel(transactions);
    }
}
