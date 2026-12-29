package com.fintech.payments;

import com.fintech.payments.bootstrap.InfrastructureConfiguration;
import com.fintech.payments.bootstrap.PaymentsCoreConfiguration;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.ports.memory.InMemoryPosTerminal;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryVirtualAccountDirectory;
import com.fintech.payments.providers.eg.EgyptianSchemeReturnStrategy;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.providers.za.SouthAfricanSchemeReturnStrategy;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Market;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Clock;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A deployment brings its own providers as beans. None of the scripted ones may stay behind unnoticed. */
class DeploymentTest {
    private final ApplicationContextRunner demo = new ApplicationContextRunner()
            .withUserConfiguration(PaymentsCoreConfiguration.class)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new);
    private final ApplicationContextRunner onARealDatabase = demo
            .withBean(PaymentStores.class, () -> PaymentStores.inMemory(new InMemoryEventLog(), Clock.systemUTC()));
    private final ApplicationContextRunner complete = onARealDatabase
            .withBean(ScreeningPort.class, InMemoryScreening::new)
            .withBean(VirtualAccountDirectoryPort.class, InMemoryVirtualAccountDirectory::new)
            .withBean(PosTerminalPort.class, InMemoryPosTerminal::new)
            .withBean("nip", OutboundProviderPort.class, () -> new SyncNipProvider("real-nip"))
            .withBean("pos", InboundProviderPort.class, NgPosInboundAdapter::new)
            .withBean("policy", RoutingPolicy.class, () -> Fixtures.priority(Market.NG, true,
                    Fixtures.candidate("real-nip", Market.NG, Fixtures.NG_BANK, 0, 10)));

    @Test
    void demoPartsBesideARealDatabaseAreRefusedByName() {
        onARealDatabase.run(context -> {
            var refusal = refusal(context.getStartupFailure());
            for (var part : Set.of("providers", "screening", "accounts", "terminals")) {
                assertTrue(refusal.contains(part), refusal);
            }
        });
        onARealDatabase.withPropertyValues("payments.demo.adapters=true").run(context -> assertNull(context.getStartupFailure()));
    }

    /** The scripted schemes of Egypt and South Africa would say that they sent money back, and send nothing. */
    @Test
    void aMarketWithoutAReturnSchemeOfItsOwnIsRefused() {
        complete.run(context -> assertTrue(refusal(context.getStartupFailure()).contains("return strategy")));
    }

    /** Callbacks can be recorded without it, and an instance that restarts during its outage has to come back. */
    /** It would print the demonstration and end, instead of serving requests. */
    @Test
    void aLocalStartKeepsRunning() {
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.profiles.active=local")
                .run(context -> assertEquals("false", context.getEnvironment().getProperty("payments.demo.run")));
    }

    @Test
    void itStartsWhileTheLedgerIsAway() {
        demo.withUserConfiguration(InfrastructureConfiguration.class).withPropertyValues("payments.formance.url=http://localhost:1")
                // As a real start has it, to read "5s".
                .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void itsOwnProvidersReplaceAllScriptedOnes() {
        complete.withBean("eg", ReturnStrategy.class, EgyptianSchemeReturnStrategy::new)
                .withBean("za", ReturnStrategy.class, SouthAfricanSchemeReturnStrategy::new)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(Set.of("real-nip"), context.getBean(PaymentsComposition.class).staffProviders().known());
                });
    }

    private static String refusal(Throwable failure) {
        assertNotNull(failure, "it started");
        var cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage();
    }
}
