package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.outbound.app.ResolveAttemptCommand;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.memory.InMemoryCommandLog;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.ports.memory.InMemoryTransactionRunner;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.routing.ProviderCandidate;
import com.fintech.payments.routing.RouteRule;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.routing.RoutingStrategy;
import com.fintech.payments.routing.RuleLevel;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Principal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Shared demo institutions, stamps, and a fixed clock. Values are fixtures, not real
 * bank codes or regulatory limits. Tests use them so a market scenario does not invent
 * a second way to build a routing policy.
 */
public final class Fixtures {
    public static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"), ZoneOffset.UTC);
    public static final InstitutionId NG_BANK = new InstitutionId("demo-ng-bank");
    public static final InstitutionId KE_WALLET = new InstitutionId("demo-ke-wallet");
    public static final InstitutionId EG_INSTANT = new InstitutionId("demo-eg-instant-bank");
    public static final InstitutionId EG_BATCH = new InstitutionId("demo-eg-batch-bank");
    public static final InstitutionId ZA_INSTANT = new InstitutionId("demo-za-instant-bank");
    public static final InstitutionId ZA_BATCH = new InstitutionId("demo-za-batch-bank");

    public static final int HEALTH_WINDOW = 4;

    private Fixtures() {
    }

    public static HealthScorer health() {
        return new HealthScorer(CLOCK, HEALTH_WINDOW, 1, Duration.ofMinutes(1));
    }

    /** One of our own accounts, credited at once. */
    public static ResolvedAccount account(String beneficiary) {
        return new ResolvedAccount(beneficiary, beneficiary, new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.NONE, beneficiary));
    }

    public static ConfigStamp stamp(Market market) {
        return new ConfigStamp("git:demo", "bundle:demo-1", market, "demo-rule", "DEFAULT", 1);
    }

    public static String group(Market market) {
        return "demo-" + market.name().toLowerCase() + "-group";
    }

    public static ProviderCandidate candidate(String code, Market market, InstitutionId institution, int priority, long cost) {
        return candidate(code, market, Set.of(institution), priority, cost);
    }

    public static ProviderCandidate candidate(String code, Market market, Set<InstitutionId> institutions, int priority, long cost) {
        return new ProviderCandidate(code, market, priority, cost, 1_000_000, 1, 100_000_000, institutions, group(market));
    }

    public static RoutingDecision decision(String provider) {
        return new RoutingDecision(UUID.randomUUID(), provider, RoutingStrategy.PRIORITY, RuleLevel.values()[0], 1, List.of(provider));
    }

    public static RoutingPolicy priority(Market market, boolean failover, ProviderCandidate... candidates) {
        return policy(market, RoutingStrategy.PRIORITY, failover, List.of(), candidates);
    }

    public static RoutingPolicy policy(
            Market market,
            RoutingStrategy strategy,
            boolean failover,
            List<RouteRule> rules,
            ProviderCandidate... candidates
    ) {
        return new RoutingPolicy(market, 1, failover, strategy, 0, group(market), List.of(candidates), rules);
    }

    /** Runs {@code work} as a command, for tests that talk to a repository directly. */
    public static <T> T inCommand(Supplier<T> work) {
        var commands = new Commands(new DomainRegistry(), new InMemoryTransactionRunner(), new InMemoryOutbox(), new InMemoryCommandLog(), List.of());
        return commands.run(Command.named("DemoCommand", (caller, params, uow) -> work.get()), null,
                new Caller(new Principal.SystemJob("test"), "demo-correlation", null));
    }

    public static void inCommand(Runnable work) {
        inCommand(() -> {
            work.run();
            return null;
        });
    }

    /** Whether a return was posted without the hold of a payout. */
    /** A decision by staff who have just looked at the transfer. */
    static ResolveAttemptCommand found(TransferRepository transfers, UUID transfer, UUID attempt, String actor, boolean paid, String evidence) {
        return new ResolveAttemptCommand(transfer, attempt, TransferAttention.Reason.of(transfers.get(transfer).attempt(attempt)), actor, paid, evidence);
    }

    static boolean sentFromTheReturnAccount(InMemoryCoreBanking ledger, IncomingCredit credit) {
        return ledger.receipts().stream().anyMatch(posting -> posting.operation().equals("SEND_RETURN")
                && posting.accountRef().equals(LedgerAccounts.returnOf(credit.id())));
    }
}
