package com.fintech.payments.bootstrap;

import com.fintech.payments.inbound.app.port.AcceptIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.HandleInboundNotificationUseCase;
import com.fintech.payments.inbound.app.port.ReceiveIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RejectIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.StaffCreditsUseCase;
import com.fintech.payments.outbound.app.StaffProvidersService;
import com.fintech.payments.outbound.app.port.HandleProviderCallbackUseCase;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.app.port.StaffTransfersUseCase;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FailingPostings;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.UndeliveredMessages;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.projection.port.QueryCustomerPaymentsUseCase;
import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.roles.DemoPlatform;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.roles.PaymentsScheduler;
import com.fintech.payments.roles.PaymentsWorkers;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.runtime.ProviderBulkhead;
import com.fintech.payments.shared.Market;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;


/**
 * Composition root. Use cases and adapters are wired with {@code @Bean} methods.
 * Domain types are not Spring stereotypes.
 */
@Configuration
@EnableConfigurationProperties(PaymentsProperties.class)
public class PaymentsCoreConfiguration {
    @Bean
    PaymentsComposition paymentsComposition(
            PaymentsProperties settings,
            ObjectProvider<ObservationRegistry> observations,
            ObjectProvider<PaymentStores> stores,
            ObjectProvider<CoreBankingPort> ledger,
            ObjectProvider<ScreeningPort> screening,
            ObjectProvider<VirtualAccountDirectoryPort> directory,
            ObjectProvider<PosTerminalPort> terminals,
            ObjectProvider<OutboundProviderPort> providers,
            ObjectProvider<InboundProviderPort> inboundProviders,
            ObjectProvider<RoutingPolicy> policies,
            ObjectProvider<ReturnStrategy> returns,
            MeterRegistry meters
    ) {
        var logging = new CommandObservations(observations.getIfAvailable(() -> ObservationRegistry.NOOP));
        var scripted = providers.stream().findAny().isEmpty();
        var builder = settings.applyTo(scripted
                ? DemoPlatform.builder(logging)
                : PaymentsComposition.builder().interceptor(logging).withoutDemoReturns());
        providers.orderedStream().forEach(builder::provider);
        inboundProviders.orderedStream().forEach(builder::inboundProvider);
        policies.orderedStream().forEach(builder::policy);
        returns.orderedStream().forEach(builder::strategy);
        requireNoDemoParts(settings, stores.getIfAvailable() != null, Map.of(
                "providers", scripted,
                "screening", screening.getIfAvailable() == null,
                "accounts", directory.getIfAvailable() == null,
                "terminals", terminals.getIfAvailable() == null));
        // A shared database means other instances can deliver, so requests need not wait for it.
        stores.ifAvailable(real -> builder.stores(real).deliverInBackground());
        ledger.ifAvailable(builder::ledger);
        screening.ifAvailable(builder::screening);
        directory.ifAvailable(builder::directory);
        terminals.ifAvailable(builder::terminals);
        var platform = builder.outsideCalls(new OutsideCallMetrics(meters)).build();
        if (directory.getIfAvailable() != null) {
            return platform;
        }
        platform.directory().bind(Market.NG, "demo-terminal-1001", new ResolvedAccount(
                "demo-terminal-1001",
                "demo-beneficiary-terminal",
                new DestinationPolicy("POS_TERMINAL", "demo-terminal-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-merchant-settlement-9")
        ));
        platform.directory().bind(Market.NG, "demo-va-1", new ResolvedAccount(
                "demo-va-1",
                "demo-beneficiary-1",
                new DestinationPolicy("VIRTUAL_ACCOUNT", "demo-owner", AcceptanceRequirement.NONE, "demo-settle-1")
        ));
        return platform;
    }

    /** They would screen nobody, know no accounts, and send payments to a script, and look healthy. */
    private static void requireNoDemoParts(PaymentsProperties settings, boolean realDatabase, Map<String, Boolean> demo) {
        var left = demo.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).sorted().toList();
        if (realDatabase && !left.isEmpty() && !settings.demo().adapters()) {
            throw new IllegalStateException("a real database is configured, but these are demo ones: " + left
                    + "; provide them as beans, or set payments.demo.adapters=true if that is what you want");
        }
    }

    @Bean
    MeterBinder providerMetrics(PaymentsComposition platform) {
        return registry -> FunctionCounter.builder("payments.provider.refused", platform.bulkhead(), ProviderBulkhead::refused)
                .description("Provider calls that found no free slot in time")
                .register(registry);
    }

    @Bean
    PrepareTransferUseCase prepareTransferUseCase(PaymentsComposition platform) {
        return platform.prepareTransfer();
    }

    @Bean
    InitiateTransferUseCase initiateTransferUseCase(PaymentsComposition platform) {
        return platform.initiateTransfer();
    }

    @Bean
    HandleProviderCallbackUseCase handleProviderCallbackUseCase(PaymentsComposition platform) {
        return platform.handleProviderCallback();
    }

    @Bean
    ReceiveIncomingCreditUseCase receiveIncomingCreditUseCase(PaymentsComposition platform) {
        return platform.receiveIncomingCredit();
    }

    @Bean
    AcceptIncomingCreditUseCase acceptIncomingCreditUseCase(PaymentsComposition platform) {
        return platform.acceptIncomingCredit();
    }

    @Bean
    RejectIncomingCreditUseCase rejectIncomingCreditUseCase(PaymentsComposition platform) {
        return platform.rejectIncomingCredit();
    }

    @Bean
    StaffCreditsUseCase staffCreditsUseCase(PaymentsComposition platform) {
        return platform.staffCredits();
    }

    @Bean
    StaffTransfersUseCase staffTransfersUseCase(PaymentsComposition platform) {
        return platform.staffTransfers();
    }

    @Bean
    StaffProvidersService staffProviders(PaymentsComposition platform) {
        return platform.staffProviders();
    }

    @Bean
    ProviderMessageLog providerMessages(PaymentsComposition platform) {
        return platform.providerMessages();
    }

    @Bean
    UndeliveredMessages undeliveredMessages(PaymentsComposition platform) {
        return platform.undeliveredMessages();
    }

    @Bean
    FailingPostings failingPostings(PaymentsComposition platform) {
        return platform.failingPostings();
    }

    @Bean
    LedgerDifferences ledgerDifferences(PaymentsComposition platform) {
        return platform.ledgerDifferences();
    }

    @Bean
    QueryCustomerPaymentsUseCase queryCustomerPaymentsUseCase(PaymentsComposition platform) {
        return platform.queryCustomerPayments();
    }

    @Bean
    HandleInboundNotificationUseCase handleInboundNotificationUseCase(PaymentsComposition platform) {
        return platform.handleInboundNotification();
    }

    @Bean
    PaymentsWorkers paymentsWorkers(PaymentsComposition platform) {
        return platform.workers();
    }

    @Bean
    PaymentsScheduler paymentsScheduler(PaymentsComposition platform) {
        return platform.scheduler();
    }
}
