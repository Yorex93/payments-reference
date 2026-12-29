package com.fintech.payments;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Locks the dependency rules the package docs describe.
 *
 * <p>{@code shared} and {@code routing} must not reach the payments contexts or the
 * market adapters. {@code outbound} and {@code inbound} must not reach each other, the
 * role package, the customer projection, or a market adapter implementation: a return
 * that is paid as a transfer calls outbound from {@code providers.support}. Each market adapter
 * package must not import the other three. {@code projection} reads snapshots, not
 * aggregates. A violation here means a scheme rule has leaked into the core, or one
 * market has started depending on another's types.
 */
@AnalyzeClasses(packages = "com.fintech.payments", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureBoundariesTest {
    private static final String[] MARKET_ADAPTERS = {
            "com.fintech.payments.providers.ng..",
            "com.fintech.payments.providers.ke..",
            "com.fintech.payments.providers.eg..",
            "com.fintech.payments.providers.za..",
            "com.fintech.payments.providers.support.."
    };

    @ArchTest
    static final ArchRule shared_has_no_outward_dependencies =
            noClasses().that().resideInAPackage("com.fintech.payments.shared..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.outbound..",
                            "com.fintech.payments.inbound..",
                            "com.fintech.payments.routing..",
                            "com.fintech.payments.providers..",
                            "com.fintech.payments.ports..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.projection..",
                            "com.fintech.payments.runtime..",
                            "com.fintech.payments.adapter..",
                            "com.fintech.payments.bootstrap..",
                            "org.springframework..",
                            "com.fasterxml.jackson..",
                            "tools.jackson.."
                    );

    @ArchTest
    static final ArchRule domain_has_no_spring_jackson_or_adapters =
            noClasses().that().resideInAnyPackage(
                            "com.fintech.payments.outbound.domain..",
                            "com.fintech.payments.inbound.domain..",
                            "com.fintech.payments.shared.."
                    )
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "org.springframework..",
                            "com.fasterxml.jackson..",
                            "tools.jackson..",
                            "com.fintech.payments.adapter..",
                            "com.fintech.payments.providers.."
                    );

    @ArchTest
    static final ArchRule application_use_cases_do_not_depend_on_spring_or_web_adapters =
            noClasses().that().resideInAnyPackage(
                            "com.fintech.payments.outbound.app..",
                            "com.fintech.payments.inbound.app..",
                            "com.fintech.payments.projection.."
                    )
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "org.springframework..",
                            "tools.jackson..",
                            "com.google.cloud..",
                            "com.fintech.payments.adapter.."
                    );

    @ArchTest
    static final ArchRule web_controllers_depend_on_use_case_ports_not_repositories =
            noClasses().that().resideInAPackage("com.fintech.payments.adapter.web..")
                    .and().haveSimpleNameEndingWith("Controller")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.outbound.store..",
                            "com.fintech.payments.inbound.store..",
                            "com.fintech.payments.adapter.spanner.."
                    )
                    .orShould().dependOnClassesThat().haveSimpleNameEndingWith("Service")
                    .orShould().dependOnClassesThat().haveSimpleName("TransferFlow")
                    .orShould().dependOnClassesThat().haveSimpleName("IncomingCreditFlow");

    @ArchTest
    static final ArchRule outbound_does_not_reach_inbound_or_adapter_implementations =
            noClasses().that().resideInAPackage("com.fintech.payments.outbound..")
                    .should().dependOnClassesThat().resideInAnyPackage(concat(
                            "com.fintech.payments.inbound..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.projection.."
                    ));

    @ArchTest
    static final ArchRule inbound_does_not_reach_outbound_or_adapter_implementations =
            noClasses().that().resideInAPackage("com.fintech.payments.inbound..")
                    .should().dependOnClassesThat().resideInAnyPackage(concat(
                            "com.fintech.payments.outbound..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.projection.."
                    ));

    @ArchTest
    static final ArchRule routing_is_decoupled_from_market_adapters =
            noClasses().that().resideInAPackage("com.fintech.payments.routing..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.outbound..",
                            "com.fintech.payments.inbound..",
                            "com.fintech.payments.providers..",
                            "com.fintech.payments.ports..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.projection..",
                            "com.fintech.payments.runtime.."
                    );

    @ArchTest
    static final ArchRule projection_does_not_reach_aggregates_or_adapters =
            noClasses().that().resideInAPackage("com.fintech.payments.projection..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.outbound..",
                            "com.fintech.payments.inbound..",
                            "com.fintech.payments.routing..",
                            "com.fintech.payments.providers..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.runtime.."
                    );

    @ArchTest
    static final ArchRule runtime_does_not_reach_aggregates_or_roles =
            noClasses().that().resideInAPackage("com.fintech.payments.runtime..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.outbound..",
                            "com.fintech.payments.inbound..",
                            "com.fintech.payments.routing..",
                            "com.fintech.payments.projection..",
                            "com.fintech.payments.roles..",
                            "com.fintech.payments.providers.ng..",
                            "com.fintech.payments.providers.ke..",
                            "com.fintech.payments.providers.eg..",
                            "com.fintech.payments.providers.za.."
                    );

    @ArchTest
    static final ArchRule outbound_market_adapters_stay_outside_the_core =
            noClasses().that().resideInAPackage("com.fintech.payments.outbound..")
                    .should().dependOnClassesThat().resideInAnyPackage(MARKET_ADAPTERS);

    @ArchTest
    static final ArchRule inbound_market_adapters_stay_outside_the_core =
            noClasses().that().resideInAPackage("com.fintech.payments.inbound..")
                    .should().dependOnClassesThat().resideInAnyPackage(MARKET_ADAPTERS);

    @ArchTest
    static final ArchRule nigeria_adapters_do_not_depend_on_other_markets =
            noClasses().that().resideInAPackage("com.fintech.payments.providers.ng..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.providers.ke..",
                            "com.fintech.payments.providers.eg..",
                            "com.fintech.payments.providers.za.."
                    );

    @ArchTest
    static final ArchRule kenya_adapters_do_not_depend_on_other_markets =
            noClasses().that().resideInAPackage("com.fintech.payments.providers.ke..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.providers.ng..",
                            "com.fintech.payments.providers.eg..",
                            "com.fintech.payments.providers.za.."
                    );

    @ArchTest
    static final ArchRule egypt_adapters_do_not_depend_on_other_markets =
            noClasses().that().resideInAPackage("com.fintech.payments.providers.eg..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.providers.ng..",
                            "com.fintech.payments.providers.ke..",
                            "com.fintech.payments.providers.za.."
                    );

    @ArchTest
    static final ArchRule south_africa_adapters_do_not_depend_on_other_markets =
            noClasses().that().resideInAPackage("com.fintech.payments.providers.za..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.fintech.payments.providers.ng..",
                            "com.fintech.payments.providers.ke..",
                            "com.fintech.payments.providers.eg.."
                    );

    private static String[] concat(String... heads) {
        var combined = new String[MARKET_ADAPTERS.length + heads.length];
        System.arraycopy(heads, 0, combined, 0, heads.length);
        System.arraycopy(MARKET_ADAPTERS, 0, combined, heads.length, MARKET_ADAPTERS.length);
        return combined;
    }
}
