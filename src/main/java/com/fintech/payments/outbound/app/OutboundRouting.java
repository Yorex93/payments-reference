package com.fintech.payments.outbound.app;

import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.routing.FaultClass;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.routing.KillSwitch;
import com.fintech.payments.routing.RouteRequest;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.routing.RoutingEngine;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Applies each market's routing policy to outbound requests. */
public final class OutboundRouting {
    private final RoutingEngine engine;
    private final Map<Market, RoutingPolicy> policies;
    private final HealthScorer health;
    private final KillSwitch killSwitch;

    public OutboundRouting(RoutingEngine engine, Map<Market, RoutingPolicy> policies, HealthScorer health, KillSwitch killSwitch) {
        this.engine = engine;
        this.policies = Map.copyOf(policies);
        this.health = health;
        this.killSwitch = killSwitch;
    }

    public boolean available(PrepareCommand request) {
        return policies.containsKey(request.market()) && choose(
                request.market(), request.destination().institutionId(), request.amount().amountMinor(), Set.of()).isPresent();
    }

    /** The next provider to try. Providers already tried are excluded, and some markets allow only one. */
    public Optional<RoutingDecision> next(Transfer transfer) {
        var policy = policies.get(transfer.market());
        if (policy == null) {
            throw new IllegalStateException("no routing policy for " + transfer.market());
        }
        if (!transfer.attempts().isEmpty() && !policy.failoverEnabled()) {
            return Optional.empty();
        }
        var tried = transfer.attempts().stream().map(Attempt::providerCode).collect(Collectors.toSet());
        return choose(transfer.market(), transfer.destination().institutionId(), transfer.amount().amountMinor(), tried);
    }

    /**
     * Feeds the answer to a send into the provider's health. A decline is left out: wrong account
     * numbers would otherwise close a route for everyone who pays that bank.
     */
    void observed(Transfer transfer, String providerCode, ProviderOutcome outcome) {
        switch (outcome) {
            case ProviderOutcome.Succeeded _, ProviderOutcome.Accepted _ ->
                    health.record(providerCode, transfer.destination().institutionId(), true, FaultClass.PROVIDER_FAULT);
            case ProviderOutcome.Unknown _ ->
                    health.record(providerCode, transfer.destination().institutionId(), false, FaultClass.PROVIDER_FAULT);
            case ProviderOutcome.Failed _ -> { }
        }
    }

    private Optional<RoutingDecision> choose(Market market, InstitutionId institutionId, long amountMinor, Set<String> tried) {
        var policy = policies.get(market);
        var request = new RouteRequest(market, institutionId, policy.defaultGroup(), amountMinor);
        return engine.choose(policy, request, health, killSwitch, tried);
    }
}
