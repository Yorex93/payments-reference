package com.fintech.payments.roles;

import com.fintech.payments.adapter.spanner.SpannerStores;
import com.fintech.payments.inbound.store.InMemoryIncomingCreditRepository;
import com.fintech.payments.inbound.store.InMemoryInternalCreditRepository;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.store.InMemoryPaymentIntentRepository;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CommandLog;
import com.fintech.payments.ports.JobPositions;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.ports.ProviderSwitches;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryJobPositions;
import com.fintech.payments.ports.memory.InMemoryLedgerDifferences;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryProviderMessageLog;
import com.fintech.payments.ports.memory.InMemoryProviderSwitches;
import com.fintech.payments.ports.memory.InMemoryReadModel;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.memory.InMemoryCustomerPaymentStore;
import com.google.cloud.spanner.DatabaseClient;

import java.time.Clock;

/** Everything that must commit together, on one database. */
public record PaymentStores(
        TransactionRunner transactions,
        PaymentIntentRepository intents,
        TransferRepository transfers,
        IncomingCreditRepository credits,
        InternalCreditRepository internalCredits,
        OutboxPort outbox,
        CommandLog commandLog,
        CustomerPaymentStore customerPayments,
        UnifiedReadModelProjection readModel,
        ProviderMessageLog providerMessages,
        ProviderSwitches providerSwitches,
        LedgerDifferences ledgerDifferences,
        JobPositions jobPositions
) {
    public static PaymentStores spanner(DatabaseClient database, Clock clock) {
        var stores = new SpannerStores(database, clock);
        return new PaymentStores(
                stores.transactions(),
                stores.intents(),
                stores.transfers(),
                stores.credits(),
                stores.internalCredits(),
                stores.outbox(),
                stores.commandLog(),
                stores.customerPayments(),
                stores.readModel(),
                stores.providerMessages(),
                stores.providerSwitches(),
                stores.ledgerDifferences(),
                stores.jobPositions()
        );
    }

    public static PaymentStores inMemory(InMemoryEventLog events, Clock clock) {
        var intents = new InMemoryPaymentIntentRepository(events);
        var transfers = new InMemoryTransferRepository(events);
        var credits = new InMemoryIncomingCreditRepository(events);
        var internalCredits = new InMemoryInternalCreditRepository(events);
        var outbox = new InMemoryOutbox(clock);
        var commandLog = new InMemoryCommandLog();
        var customerPayments = new InMemoryCustomerPaymentStore();
        var transactions = new InMemoryTransactionRunner(
                intents, transfers, credits, internalCredits, events, outbox, customerPayments, commandLog);
        return new PaymentStores(transactions, intents, transfers, credits, internalCredits, outbox, commandLog,
                customerPayments, new InMemoryReadModel(), new InMemoryProviderMessageLog(), new InMemoryProviderSwitches(),
                new InMemoryLedgerDifferences(clock), new InMemoryJobPositions(clock));
    }
}
