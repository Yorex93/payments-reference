package com.fintech.payments.routing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Picks at most one provider. It does not submit, and it does not know which market
 * adapter will perform the send. That split keeps a scheme outage from being encoded
 * as a special case inside {@code Transfer}.
 *
 * <p>Eligibility is applied before rules: wrong market, already tried, draining,
 * institution not reached, amount outside the band, liquidity under the floor, or
 * health {@code DOWN}. What remains is ordered by exactly one rule level. Institution
 * rules beat group rules, which beat default rules. A lower level is not merged in
 * when a higher level has any rule, so a pin at the institution cannot be quietly
 * overridden by a cheaper default.
 */
public final class RoutingEngine {
    public Optional<RoutingDecision> choose(
            RoutingPolicy policy,
            RouteRequest request,
            HealthScorer health,
            KillSwitch killSwitch,
            Set<String> excludedProviders
    ) {
        if (policy.market() != request.market()) {
            return Optional.empty();
        }
        var excluded = excludedProviders == null ? Set.<String>of() : Set.copyOf(excludedProviders);
        var eligible = new ArrayList<ProviderCandidate>();
        for (var candidate : policy.candidates()) {
            if (candidate.market() != request.market()) {
                continue;
            }
            if (excluded.contains(candidate.providerCode())) {
                continue;
            }
            if (killSwitch.isStopped(candidate.providerCode())) {
                continue;
            }
            if (!candidate.reaches(request.institutionId())) {
                continue;
            }
            if (!candidate.amountFits(request.amountMinor())) {
                continue;
            }
            if (candidate.liquidity() < policy.liquidityFloor()) {
                continue;
            }
            if (health.state(candidate.providerCode(), request.institutionId()) == HealthState.DOWN) {
                continue;
            }
            eligible.add(candidate);
        }
        var ruled = applyRules(policy, request, eligible, health);
        if (ruled.candidates().isEmpty()) {
            return Optional.empty();
        }
        var ordered = ruled.candidates();
        return Optional.of(new RoutingDecision(
                UUID.randomUUID(),
                ordered.getFirst().providerCode(),
                policy.strategy(),
                ruled.level(),
                policy.version(),
                ordered.stream().map(ProviderCandidate::providerCode).toList()
        ));
    }

    private Ruled applyRules(RoutingPolicy policy, RouteRequest request, List<ProviderCandidate> eligible, HealthScorer health) {
        var institutionRules = policy.rules().stream()
                .filter(rule -> rule.level() == RuleLevel.INSTITUTION && rule.target().equals(request.institutionId().value()))
                .toList();
        var groupRules = policy.rules().stream()
                .filter(rule -> rule.level() == RuleLevel.GROUP && rule.target().equals(request.institutionGroup()))
                .toList();
        var defaultRules = policy.rules().stream()
                .filter(rule -> rule.level() == RuleLevel.DEFAULT)
                .toList();
        final RuleLevel level;
        final List<RouteRule> selected;
        // Precedence is exclusive: institution, else group, else default.
        // A hit at a higher level discards the lower levels entirely.
        if (!institutionRules.isEmpty()) {
            level = RuleLevel.INSTITUTION;
            selected = institutionRules;
        } else if (!groupRules.isEmpty()) {
            level = RuleLevel.GROUP;
            selected = groupRules;
        } else {
            level = RuleLevel.DEFAULT;
            selected = defaultRules;
        }
        if (selected.isEmpty()) {
            return new Ruled(level, order(policy.strategy(), eligible, request, health));
        }
        var pin = selected.stream().filter(rule -> rule.mode() == RuleMode.PIN).findFirst();
        if (pin.isPresent()) {
            // PIN replaces ordering. If that provider was already filtered out, the
            // decision is empty rather than falling through to the next level.
            var code = pin.get().providerCode();
            var pinned = eligible.stream().filter(candidate -> candidate.providerCode().equals(code)).toList();
            return new Ruled(level, pinned);
        }
        var excluded = selected.stream()
                .filter(rule -> rule.mode() == RuleMode.EXCLUDE)
                .map(RouteRule::providerCode)
                .collect(Collectors.toSet());
        var preferred = selected.stream()
                .filter(rule -> rule.mode() == RuleMode.PREFER)
                .map(RouteRule::providerCode)
                .collect(Collectors.toSet());
        var preferredCandidates = new ArrayList<ProviderCandidate>();
        var others = new ArrayList<ProviderCandidate>();
        for (var candidate : eligible) {
            if (excluded.contains(candidate.providerCode())) {
                continue;
            }
            if (preferred.contains(candidate.providerCode())) {
                preferredCandidates.add(candidate);
            } else {
                others.add(candidate);
            }
        }
        var orderedPreferred = order(policy.strategy(), preferredCandidates, request, health);
        var orderedOthers = order(policy.strategy(), others, request, health);
        var combined = new ArrayList<ProviderCandidate>();
        combined.addAll(orderedPreferred);
        combined.addAll(orderedOthers);
        return new Ruled(level, List.copyOf(combined));
    }

    private List<ProviderCandidate> order(
            RoutingStrategy strategy,
            List<ProviderCandidate> candidates,
            RouteRequest request,
            HealthScorer health
    ) {
        var comparator = switch (strategy) {
            case PRIORITY -> Comparator.comparingInt(ProviderCandidate::priority);
            case LOWEST_COST -> Comparator.comparingLong(ProviderCandidate::costMinor)
                    .thenComparingInt(ProviderCandidate::priority);
            case HEALTH_WEIGHTED -> Comparator
                    .comparingDouble((ProviderCandidate candidate) -> health.rankingScore(candidate.providerCode(), request.institutionId()))
                    .reversed()
                    .thenComparingInt(ProviderCandidate::priority);
        };
        return candidates.stream().sorted(comparator).toList();
    }

    private record Ruled(RuleLevel level, List<ProviderCandidate> candidates) {
    }
}
