package com.fintech.payments;

import com.fintech.payments.routing.FaultClass;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.routing.HealthState;
import com.fintech.payments.routing.KillSwitch;
import com.fintech.payments.routing.RouteRequest;
import com.fintech.payments.routing.RouteRule;
import com.fintech.payments.routing.RoutingEngine;
import com.fintech.payments.routing.RoutingStrategy;
import com.fintech.payments.routing.RuleLevel;
import com.fintech.payments.routing.RuleMode;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins routing precedence and health attribution. Institution rules beat group rules,
 * which beat the default. A {@code PROVIDER_FAULT} can take a provider down for every
 * institution; a {@code DESTINATION_FAULT} only damages that pair. A kill switch removes
 * a provider before either window fills.
 */
class RoutingAndHealthTest {
    private final RoutingEngine engine = new RoutingEngine();
    private final InstitutionId alpha = new InstitutionId("demo-ng-alpha");
    private final InstitutionId beta = new InstitutionId("demo-ng-beta");

    @Test
    void priorityInstitutionGroupAndDefaultRulesResolveInThatOrder() {
        var health = Fixtures.health();
        var switches = new KillSwitch();
        var first = Fixtures.candidate("demo-provider-a", Market.NG, Set.of(alpha, beta), 0, 30);
        var second = Fixtures.candidate("demo-provider-b", Market.NG, Set.of(alpha, beta), 5, 10);
        var third = Fixtures.candidate("demo-provider-c", Market.NG, Set.of(alpha, beta), 9, 1);

        var priority = engine.choose(
                Fixtures.priority(Market.NG, true, first, second, third),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-a", priority.providerCode());
        assertEquals(RuleLevel.DEFAULT, priority.matchedLevel());

        var pinned = engine.choose(
                Fixtures.policy(Market.NG, RoutingStrategy.PRIORITY, true, List.of(
                        new RouteRule(RuleLevel.INSTITUTION, alpha.value(), RuleMode.PIN, "demo-provider-c"),
                        new RouteRule(RuleLevel.GROUP, Fixtures.group(Market.NG), RuleMode.PIN, "demo-provider-b")
                ), first, second, third),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-c", pinned.providerCode());
        assertEquals(RuleLevel.INSTITUTION, pinned.matchedLevel());

        var grouped = engine.choose(
                Fixtures.policy(Market.NG, RoutingStrategy.PRIORITY, true, List.of(
                        new RouteRule(RuleLevel.GROUP, Fixtures.group(Market.NG), RuleMode.EXCLUDE, "demo-provider-a"),
                        new RouteRule(RuleLevel.DEFAULT, "*", RuleMode.PREFER, "demo-provider-a")
                ), first, second, third),
                request(beta),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-b", grouped.providerCode());
        assertEquals(RuleLevel.GROUP, grouped.matchedLevel());
    }

    @Test
    void preferBeatsPriorityAndCostAndHealthChooseAmongTheRest() {
        var health = Fixtures.health();
        var switches = new KillSwitch();
        var expensive = Fixtures.candidate("demo-provider-a", Market.NG, alpha, 0, 50);
        var cheap = Fixtures.candidate("demo-provider-b", Market.NG, alpha, 4, 5);
        var preferred = engine.choose(
                Fixtures.policy(Market.NG, RoutingStrategy.PRIORITY, true, List.of(
                        new RouteRule(RuleLevel.INSTITUTION, alpha.value(), RuleMode.PREFER, "demo-provider-b")
                ), expensive, cheap),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-b", preferred.providerCode());

        var lowestCost = engine.choose(
                Fixtures.policy(Market.NG, RoutingStrategy.LOWEST_COST, true, List.of(), expensive, cheap),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-b", lowestCost.providerCode());
        assertEquals(RoutingStrategy.LOWEST_COST, lowestCost.strategy());

        recordFaults(health, "demo-provider-a", alpha, false, 2);
        recordFaults(health, "demo-provider-a", alpha, true, 2);
        recordFaults(health, "demo-provider-b", alpha, true, 4);
        var weighted = engine.choose(
                Fixtures.policy(Market.NG, RoutingStrategy.HEALTH_WEIGHTED, true, List.of(), expensive, cheap),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-b", weighted.providerCode());
        assertEquals(HealthState.DEGRADED, health.state("demo-provider-a", alpha));
        assertEquals(HealthState.HEALTHY, health.state("demo-provider-b", alpha));
    }

    @Test
    void killSwitchDrainOverridesAHealthyProvider() {
        var health = Fixtures.health();
        var switches = new KillSwitch();
        switches.stopOnly(Set.of("demo-provider-a"));
        var decision = engine.choose(
                Fixtures.priority(
                        Market.NG,
                        true,
                        Fixtures.candidate("demo-provider-a", Market.NG, alpha, 0, 1),
                        Fixtures.candidate("demo-provider-b", Market.NG, alpha, 3, 9)
                ),
                request(alpha),
                health,
                switches,
                Set.of()
        ).orElseThrow();
        assertEquals("demo-provider-b", decision.providerCode());
        assertEquals(HealthState.INSUFFICIENT_DATA, health.state("demo-provider-a", alpha));
    }

    @Test
    void providerFaultsAndDestinationFaultsScoreDifferentScopes() {
        var health = Fixtures.health();
        recordFaults(health, "demo-provider-a", alpha, false, Fixtures.HEALTH_WINDOW);
        assertEquals(HealthState.DOWN, health.state("demo-provider-a", alpha));
        assertEquals(HealthState.DOWN, health.state("demo-provider-a", beta));

        var pairOnly = Fixtures.health();
        for (var index = 0; index < Fixtures.HEALTH_WINDOW; index++) {
            pairOnly.record("demo-provider-a", alpha, false, FaultClass.DESTINATION_FAULT);
        }
        assertEquals(HealthState.DOWN, pairOnly.state("demo-provider-a", alpha));
        assertEquals(HealthState.INSUFFICIENT_DATA, pairOnly.state("demo-provider-a", beta));

        var sliding = Fixtures.health();
        recordFaults(sliding, "demo-provider-a", alpha, false, Fixtures.HEALTH_WINDOW);
        assertEquals(HealthState.DOWN, sliding.state("demo-provider-a", alpha));
        recordFaults(sliding, "demo-provider-a", alpha, true, Fixtures.HEALTH_WINDOW);
        assertEquals(HealthState.HEALTHY, sliding.state("demo-provider-a", alpha));

        var switches = new KillSwitch();
        var blocked = engine.choose(
                Fixtures.priority(Market.NG, true, Fixtures.candidate("demo-provider-a", Market.NG, Set.of(alpha, beta), 0, 1)),
                request(alpha),
                health,
                switches,
                Set.of()
        );
        assertTrue(blocked.isEmpty());
        var otherInstitution = engine.choose(
                Fixtures.priority(Market.NG, true, Fixtures.candidate("demo-provider-a", Market.NG, Set.of(alpha, beta), 0, 1)),
                request(beta),
                pairOnly,
                switches,
                Set.of()
        );
        assertTrue(otherInstitution.isPresent());
    }

    private RouteRequest request(InstitutionId institution) {
        return new RouteRequest(Market.NG, institution, Fixtures.group(Market.NG), 10_000);
    }

    private static void recordFaults(HealthScorer health, String provider, InstitutionId institution, boolean success, int times) {
        for (var index = 0; index < times; index++) {
            health.record(provider, institution, success, FaultClass.PROVIDER_FAULT);
        }
    }
}
