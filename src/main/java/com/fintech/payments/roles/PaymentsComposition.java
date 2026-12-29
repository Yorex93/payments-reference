package com.fintech.payments.roles;

import com.fintech.payments.inbound.app.AcceptIncomingCreditService;
import com.fintech.payments.inbound.app.CreditsNeedingAttention;
import com.fintech.payments.inbound.app.ExpireIncomingCreditService;
import com.fintech.payments.inbound.app.HandleInboundNotificationService;
import com.fintech.payments.inbound.app.IncomingCreditFlow;
import com.fintech.payments.inbound.app.ReceiveIncomingCreditService;
import com.fintech.payments.inbound.app.RecoverIncomingCreditService;
import com.fintech.payments.inbound.app.RejectIncomingCreditService;
import com.fintech.payments.inbound.app.RequestIncomingCreditReturnService;
import com.fintech.payments.inbound.app.ReturnFlow;
import com.fintech.payments.inbound.app.StaffCreditsService;
import com.fintech.payments.inbound.app.port.AcceptIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.HandleInboundNotificationUseCase;
import com.fintech.payments.inbound.app.port.ReceiveIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RejectIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.StaffCreditsUseCase;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.app.HandleProviderCallbackService;
import com.fintech.payments.outbound.app.InitiateTransferService;
import com.fintech.payments.outbound.app.OutboundRouting;
import com.fintech.payments.outbound.app.PrepareTransferService;
import com.fintech.payments.outbound.app.QueryProviderStatusService;
import com.fintech.payments.outbound.app.RecoverTransferService;
import com.fintech.payments.outbound.app.StaffProvidersService;
import com.fintech.payments.outbound.app.StaffTransfersService;
import com.fintech.payments.outbound.app.TransferFlow;
import com.fintech.payments.outbound.app.TransfersNeedingAttention;
import com.fintech.payments.outbound.app.port.HandleProviderCallbackUseCase;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.app.port.StaffTransfersUseCase;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FailingPostings;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.OutboxDrainer;
import com.fintech.payments.ports.OutboxPort;
import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.TransactionRunner;
import com.fintech.payments.ports.UndeliveredMessages;
import com.fintech.payments.ports.UnifiedReadModelProjection;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.ports.memory.DelegatingInternalCreditPort;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryPosTerminal;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.ports.memory.InMemoryVirtualAccountDirectory;
import com.fintech.payments.projection.CustomerPaymentDriftRepair;
import com.fintech.payments.projection.CustomerPaymentProjector;
import com.fintech.payments.projection.CustomerPaymentQuery;
import com.fintech.payments.projection.CustomerPaymentStore;
import com.fintech.payments.projection.MegaMerchantShards;
import com.fintech.payments.projection.QueryCustomerPaymentsService;
import com.fintech.payments.projection.port.QueryCustomerPaymentsUseCase;
import com.fintech.payments.providers.eg.EgyptianSchemeReturnStrategy;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.support.FixedProviderRegistry;
import com.fintech.payments.providers.support.OutboundTransferReturnStrategy;
import com.fintech.payments.providers.za.SouthAfricanSchemeReturnStrategy;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.routing.KillSwitch;
import com.fintech.payments.routing.RoutingEngine;
import com.fintech.payments.runtime.BoundedLookups;
import com.fintech.payments.runtime.BoundedTerminals;
import com.fintech.payments.runtime.BulkheadedProviderRegistry;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.runtime.GuardedCoreBanking;
import com.fintech.payments.runtime.OutboxRelay;
import com.fintech.payments.runtime.ProviderBulkhead;
import com.fintech.payments.shared.Market;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Composition root for the four roles. One graph is built so the demo and the tests
 * share the wiring production would split across processes: api, callbacks, workers,
 * scheduler.
 *
 * <p>Default return strategies are installed here, not inside the aggregates:
 * Nigeria and Kenya get {@link com.fintech.payments.providers.support.OutboundTransferReturnStrategy},
 * Egypt and South Africa get scripted scheme returns unless a deployment brings its own. The relay reaches inbound through a delegating port, because it is built first.
 */
public final class PaymentsComposition {
    public static final Duration DEMO_ACCEPTANCE_WINDOW = Duration.ofMinutes(15);
    public static final Duration DEMO_INTENT_TTL = Duration.ofMinutes(15);
    public static final Duration DEMO_RECOVER_AFTER = Duration.ofMinutes(2);
    public static final int DEMO_RELAY_CONCURRENCY = 64;
    public static final int DEMO_LEDGER_CHECK_AT_ONCE = 32;
    public static final int DEMO_BULKHEAD_PERMITS = 32;
    public static final Duration DEMO_BULKHEAD_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration DEMO_PROVIDER_TIMEOUT = Duration.ofSeconds(30);
    /** Five attempts in about a day. */
    public static final List<Duration> DEMO_RETURN_RETRY_AFTER =
            List.of(Duration.ofMinutes(15), Duration.ofHours(1), Duration.ofHours(4), Duration.ofHours(18));
    public static final Duration DEMO_REVIEW_WITHIN = Duration.ofDays(1);
    public static final Duration DEMO_GIVE_UP_SENDING_AFTER = Duration.ofDays(1);
    public static final Duration DEMO_STUCK_AFTER = Duration.ofMinutes(30);
    public static final Duration DEMO_LOOKUP_TIMEOUT = Duration.ofSeconds(5);
    /** A batch scheme over a long weekend. */
    public static final Duration DEMO_CONFIRM_WITHIN = Duration.ofDays(5);

    private final CoreBankingPort ledger;
    private final OutboxPort outbox;
    private final UnifiedReadModelProjection readModel;
    private final CustomerPaymentStore customerPayments;
    private final CustomerPaymentQuery customerPaymentQuery;
    private final CustomerPaymentDriftRepair driftRepair;
    private final MegaMerchantShards megaMerchants;
    private final ProviderBulkhead bulkhead;
    private final PosTerminalPort terminals;
    private final ScreeningPort screening;
    private final InMemoryEventLog events;
    private final VirtualAccountDirectoryPort directory;
    private final TransferRepository transfers;
    private final IncomingCreditRepository credits;
    private final InternalCreditRepository internalCredits;
    private final HealthScorer health;
    private final KillSwitch killSwitch;
    private final TransferFlow outbound;
    private final PrepareTransferUseCase prepareTransfer;
    private final IncomingCreditFlow inbound;
    private final ReturnFlow returnFlow;
    private final StaffCreditsUseCase staffCredits;
    private final StaffTransfersUseCase staffTransfers;
    private final StaffProvidersService staffProviders;
    private final ProviderMessageLog providerMessages;
    private final LedgerDifferences ledgerDifferences;
    private final PaymentsApi api;
    private final PaymentsCallbacks callbacks;
    private final HandleInboundNotificationUseCase handleInbound;
    private final PaymentsWorkers workers;
    private final PaymentsScheduler scheduler;
    private final Clock clock;
    private final TransactionRunner transactions;

    /** Wires everything. {@link PaymentsBuilder} holds what may differ. */
    PaymentsComposition(PaymentsBuilder builder) {
        builder.requireKnownProviders();
        builder.requireRecoveryAfterProviders();
        this.ledger = builder.ledger;
        this.health = builder.health != null ? builder.health : new HealthScorer(
                builder.clock, HealthScorer.DEMO_WINDOW, HealthScorer.DEMO_MIN_SAMPLES, HealthScorer.DEMO_FORGET_AFTER);
        this.killSwitch = builder.killSwitch;
        this.screening = builder.screening;
        this.directory = builder.directory;
        this.clock = builder.clock;
        var guardedLedger = new GuardedCoreBanking(ledger, builder.outsideCalls);
        this.events = new InMemoryEventLog();
        var stores = builder.stores != null ? builder.stores : PaymentStores.inMemory(events, clock);
        this.outbox = stores.outbox();
        this.readModel = stores.readModel();
        this.customerPayments = stores.customerPayments();
        this.transfers = stores.transfers();
        this.credits = stores.credits();
        this.internalCredits = stores.internalCredits();
        this.transactions = stores.transactions();
        this.megaMerchants = new MegaMerchantShards();
        builder.hotAccounts.forEach(megaMerchants::flag);
        var projector = new CustomerPaymentProjector(customerPayments, megaMerchants);
        this.customerPaymentQuery = new CustomerPaymentQuery(customerPayments, megaMerchants);
        this.bulkhead = new ProviderBulkhead(builder.bulkheadPermits, builder.bulkheadTimeout, builder.providerLimits);
        this.terminals = builder.terminals;
        var internalCreditPort = new DelegatingInternalCreditPort();
        var relay = new OutboxRelay(
                outbox,
                new IntentDelivery(guardedLedger, stores.readModel(), projector,
                        new BoundedTerminals(terminals, builder.lookupTimeout, Math.max(1, builder.relayConcurrency / 4), builder.outsideCalls),
                        internalCreditPort, clock),
                clock,
                "relay-" + UUID.randomUUID(),
                builder.relayConcurrency
        );
        var afterCommit = builder.deliverInBackground ? OutboxDrainer.BACKGROUND : relay;
        this.driftRepair = new CustomerPaymentDriftRepair(customerPayments, projector, transactions);
        var registry = new DomainRegistry()
                .register(PaymentIntent.class, stores.intents())
                .register(Transfer.class, transfers)
                .register(IncomingCredit.class, credits)
                .register(InternalCredit.class, internalCredits);
        var commands = new Commands(registry, transactions, outbox, stores.commandLog(), builder.interceptors);
        var routing = new OutboundRouting(new RoutingEngine(), builder.policies, health, killSwitch);
        this.staffProviders = new StaffProvidersService(stores.providerSwitches(), killSwitch,
                builder.providers.stream().map(OutboundProviderPort::providerCode).collect(Collectors.toSet()));
        this.providerMessages = stores.providerMessages();
        this.ledgerDifferences = stores.ledgerDifferences();
        var lookups = new BoundedLookups(screening, directory, builder.lookupTimeout, builder.outsideCalls);
        this.outbound = new TransferFlow(
                commands,
                stores.intents(),
                transfers,
                routing,
                new BulkheadedProviderRegistry(new FixedProviderRegistry(builder.providers), bulkhead,
                        builder.longestProviderCall(), builder.outsideCalls),
                guardedLedger,
                afterCommit,
                lookups,
                lookups,
                clock,
                builder.recoverAfter,
                builder.recoverAfter.minus(builder.longestProviderCall()),
                builder.giveUpSendingAfter
        );
        this.prepareTransfer = new PrepareTransferService(commands, routing, clock, builder.intentTtl);
        var initiateTransfer = new InitiateTransferService(outbound);
        var handleCallback = new HandleProviderCallbackService(outbound, transfers);
        var statusQuery = new QueryProviderStatusService(outbound);
        // Market return mechanics are chosen once, at the edge. The inbound service
        // only asks the catalog.
        for (var market : List.of(Market.NG, Market.KE)) {
            builder.strategies.putIfAbsent(market,
                    new OutboundTransferReturnStrategy(market, prepareTransfer, initiateTransfer, transfers::get));
        }
        if (builder.demoReturns) {
            builder.strategies.putIfAbsent(Market.EG, new EgyptianSchemeReturnStrategy());
            builder.strategies.putIfAbsent(Market.ZA, new SouthAfricanSchemeReturnStrategy());
        }
        var returns = new MapReturnStrategies(builder.strategies, builder.providerTimeout);
        this.returnFlow = new ReturnFlow(
                commands,
                credits,
                guardedLedger,
                afterCommit,
                returns,
                clock,
                builder.recoverAfter,
                builder.recoverAfter.minus(builder.longestProviderCall()),
                builder.returnRetryAfter
        );
        this.inbound = new IncomingCreditFlow(
                commands,
                credits,
                internalCredits,
                lookups,
                lookups,
                guardedLedger,
                afterCommit,
                returnFlow,
                clock,
                builder.acceptanceWindow,
                builder.recoverAfter,
                builder.reviewWithin
        );
        var attention = new CreditsNeedingAttention(credits, returns, clock, builder.recoverAfter, builder.reviewWithin, builder.stuckAfter);
        this.staffCredits = new StaffCreditsService(inbound, returnFlow, attention);
        var transferAttention = new TransfersNeedingAttention(transfers, clock, builder.reviewWithin, builder.confirmWithin, builder.stuckAfter);
        this.staffTransfers = new StaffTransfersService(outbound, transferAttention);
        internalCreditPort.setDelegate(inbound); // the relay was built before the flow it reports to
        var receiveCredit = new ReceiveIncomingCreditService(inbound);
        var acceptCredit = new AcceptIncomingCreditService(inbound);
        var rejectCredit = new RejectIncomingCreditService(returnFlow);
        var expireCredit = new ExpireIncomingCreditService(returnFlow);
        var requestReturn = new RequestIncomingCreditReturnService(returnFlow);
        this.api = new PaymentsApi(prepareTransfer, initiateTransfer, acceptCredit, rejectCredit, requestReturn);
        this.handleInbound = new HandleInboundNotificationService(receiveCredit, builder.inboundProviders);
        this.callbacks = new PaymentsCallbacks(handleCallback, receiveCredit, builder.inboundProviders);
        this.workers = new PaymentsWorkers(outbox, relay);
        this.scheduler = new PaymentsScheduler(statusQuery, bulkhead::questionsAtOnce, new RecoverTransferService(outbound), new RecoverIncomingCreditService(inbound),
                expireCredit, transfers, credits, internalCredits, driftRepair, attention, transferAttention,
                new LedgerCheck(transfers, credits, internalCredits, outbound, guardedLedger, stores.ledgerDifferences(), builder.ledgerCheckAtOnce),
                stores.ledgerDifferences(), stores.jobPositions(), clock, builder.recoverAfter);
    }

    public static PaymentsBuilder builder() {
        return new PaymentsBuilder();
    }

    public InMemoryCoreBanking ledger() {
        return demo(ledger, InMemoryCoreBanking.class);
    }

    public InMemoryOutbox outbox() {
        return demo(outbox, InMemoryOutbox.class);
    }

    public UnifiedReadModelProjection readModel() {
        return readModel;
    }

    public CustomerPaymentStore customerPayments() {
        return customerPayments;
    }

    public CustomerPaymentQuery customerPaymentQuery() {
        return customerPaymentQuery;
    }

    public CustomerPaymentDriftRepair driftRepair() {
        return driftRepair;
    }

    public MegaMerchantShards megaMerchants() {
        return megaMerchants;
    }

    public ProviderBulkhead bulkhead() {
        return bulkhead;
    }

    public InMemoryPosTerminal terminals() {
        return demo(terminals, InMemoryPosTerminal.class);
    }

    public InMemoryScreening screening() {
        return demo(screening, InMemoryScreening.class);
    }

    public InMemoryEventLog events() {
        return events;
    }

    public InMemoryVirtualAccountDirectory directory() {
        return demo(directory, InMemoryVirtualAccountDirectory.class);
    }

    public TransferRepository transfers() {
        return transfers;
    }

    public IncomingCreditRepository credits() {
        return credits;
    }

    public InternalCreditRepository internalCredits() {
        return internalCredits;
    }

    public HealthScorer health() {
        return health;
    }

    public KillSwitch killSwitch() {
        return killSwitch;
    }

    public TransferFlow outbound() {
        return outbound;
    }

    public IncomingCreditFlow inbound() {
        return inbound;
    }

    public PaymentsApi api() {
        return api;
    }

    public PrepareTransferUseCase prepareTransfer() {
        return prepareTransfer;
    }

    public InitiateTransferUseCase initiateTransfer() {
        return new InitiateTransferService(outbound);
    }

    public HandleProviderCallbackUseCase handleProviderCallback() {
        return new HandleProviderCallbackService(outbound, transfers);
    }

    public ReceiveIncomingCreditUseCase receiveIncomingCredit() {
        return new ReceiveIncomingCreditService(inbound);
    }

    public HandleInboundNotificationUseCase handleInboundNotification() {
        return handleInbound;
    }

    public AcceptIncomingCreditUseCase acceptIncomingCredit() {
        return new AcceptIncomingCreditService(inbound);
    }

    public RejectIncomingCreditUseCase rejectIncomingCredit() {
        return new RejectIncomingCreditService(returnFlow);
    }

    public StaffCreditsUseCase staffCredits() {
        return staffCredits;
    }

    public StaffTransfersUseCase staffTransfers() {
        return staffTransfers;
    }

    public StaffProvidersService staffProviders() {
        return staffProviders;
    }

    public ProviderMessageLog providerMessages() {
        return providerMessages;
    }

    public UndeliveredMessages undeliveredMessages() {
        return outbox;
    }

    public FailingPostings failingPostings() {
        return new FailingPostings(outbox, ledger);
    }

    public LedgerDifferences ledgerDifferences() {
        return ledgerDifferences;
    }

    public QueryCustomerPaymentsUseCase queryCustomerPayments() {
        return new QueryCustomerPaymentsService(customerPaymentQuery);
    }

    public PaymentsCallbacks callbacks() {
        return callbacks;
    }

    public PaymentsWorkers workers() {
        return workers;
    }

    public PaymentsScheduler scheduler() {
        return scheduler;
    }

    public Clock clock() {
        return clock;
    }

    public InMemoryTransactionRunner transactions() {
        return demo(transactions, InMemoryTransactionRunner.class);
    }

    /** For demos and tests that look inside an in-memory double. */
    private static <T> T demo(Object part, Class<T> type) {
        if (!type.isInstance(part)) {
            throw new IllegalStateException("this platform does not use " + type.getSimpleName());
        }
        return type.cast(part);
    }
}
