package com.fintech.payments.roles;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.PosTerminalPort;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryPosTerminal;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryVirtualAccountDirectory;
import com.fintech.payments.providers.spi.InboundProviderPort;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.routing.HealthScorer;
import com.fintech.payments.routing.KillSwitch;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.runtime.CommandInterceptor;
import com.fintech.payments.runtime.CommandLogging;
import com.fintech.payments.runtime.OutsideCalls;
import com.fintech.payments.shared.Market;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What may differ between a demo, a test, and a deployment. The defaults build a platform
 * that runs in memory.
 */
public final class PaymentsBuilder {
    final List<OutboundProviderPort> providers = new ArrayList<>();
    final List<InboundProviderPort> inboundProviders = new ArrayList<>();
    final Map<Market, RoutingPolicy> policies = new EnumMap<>(Market.class);
    final Map<Market, ReturnStrategy> strategies = new EnumMap<>(Market.class);
    final List<CommandInterceptor> interceptors = new ArrayList<>(List.of(new CommandLogging()));
    VirtualAccountDirectoryPort directory = new InMemoryVirtualAccountDirectory();
    PosTerminalPort terminals = new InMemoryPosTerminal();
    CoreBankingPort ledger = new InMemoryCoreBanking();
    PaymentStores stores;
    boolean deliverInBackground;
    boolean demoReturns = true;
    Clock clock = Clock.systemUTC();
    /** Null for one with the usual limits. */
    HealthScorer health;
    KillSwitch killSwitch = new KillSwitch();
    ScreeningPort screening = new InMemoryScreening();
    Duration acceptanceWindow = PaymentsComposition.DEMO_ACCEPTANCE_WINDOW;
    Duration intentTtl = PaymentsComposition.DEMO_INTENT_TTL;
    int bulkheadPermits = PaymentsComposition.DEMO_BULKHEAD_PERMITS;
    Duration bulkheadTimeout = PaymentsComposition.DEMO_BULKHEAD_TIMEOUT;
    Duration providerTimeout = PaymentsComposition.DEMO_PROVIDER_TIMEOUT;
    Map<String, Integer> providerLimits = Map.of();
    Duration recoverAfter = PaymentsComposition.DEMO_RECOVER_AFTER;
    List<Duration> returnRetryAfter = PaymentsComposition.DEMO_RETURN_RETRY_AFTER;
    Duration reviewWithin = PaymentsComposition.DEMO_REVIEW_WITHIN;
    Duration giveUpSendingAfter = PaymentsComposition.DEMO_GIVE_UP_SENDING_AFTER;
    Duration confirmWithin = PaymentsComposition.DEMO_CONFIRM_WITHIN;
    Duration stuckAfter = PaymentsComposition.DEMO_STUCK_AFTER;
    Duration lookupTimeout = PaymentsComposition.DEMO_LOOKUP_TIMEOUT;
    OutsideCalls outsideCalls = OutsideCalls.UNWATCHED;
    Set<String> hotAccounts = Set.of();
    int relayConcurrency = PaymentsComposition.DEMO_RELAY_CONCURRENCY;
    int ledgerCheckAtOnce = PaymentsComposition.DEMO_LEDGER_CHECK_AT_ONCE;

    public PaymentsBuilder provider(OutboundProviderPort provider) {
        providers.add(provider);
        return this;
    }

    public PaymentsBuilder inboundProvider(InboundProviderPort provider) {
        inboundProviders.add(provider);
        return this;
    }

    public PaymentsBuilder policy(RoutingPolicy policy) {
        policies.put(policy.market(), policy);
        return this;
    }

    public PaymentsBuilder strategy(ReturnStrategy strategy) {
        strategies.put(strategy.market(), strategy);
        return this;
    }

    public PaymentsBuilder account(Market market, String accountRef, ResolvedAccount account) {
        if (!(directory instanceof InMemoryVirtualAccountDirectory accounts)) {
            throw new IllegalStateException("accounts are bound in the directory this platform was given");
        }
        accounts.bind(market, accountRef, account);
        return this;
    }

    public PaymentsBuilder directory(VirtualAccountDirectoryPort directory) {
        this.directory = directory;
        return this;
    }

    public PaymentsBuilder terminals(PosTerminalPort terminals) {
        this.terminals = terminals;
        return this;
    }

    /** Added inside the ones already there. Logging is always outermost. */
    public PaymentsBuilder interceptor(CommandInterceptor interceptor) {
        interceptors.add(interceptor);
        return this;
    }

    public PaymentsBuilder clock(Clock clock) {
        this.clock = clock;
        return this;
    }

    public PaymentsBuilder health(HealthScorer health) {
        this.health = health;
        return this;
    }

    public PaymentsBuilder killSwitch(KillSwitch killSwitch) {
        this.killSwitch = killSwitch;
        return this;
    }

    public PaymentsBuilder screening(ScreeningPort screening) {
        this.screening = screening;
        return this;
    }

    public PaymentsBuilder acceptanceWindow(Duration acceptanceWindow) {
        this.acceptanceWindow = acceptanceWindow;
        return this;
    }

    public PaymentsBuilder bulkhead(int permits, Duration acquireTimeout) {
        this.bulkheadPermits = permits;
        this.bulkheadTimeout = acquireTimeout;
        return this;
    }

    /** How long one provider call may take before its outcome counts as unknown. */
    public PaymentsBuilder providerTimeout(Duration timeout) {
        this.providerTimeout = timeout;
        return this;
    }

    /** Calls at once, by provider code, where a provider differs from {@link #bulkhead}. */
    public PaymentsBuilder providerLimits(Map<String, Integer> limits) {
        this.providerLimits = Map.copyOf(limits);
        return this;
    }

    /** How long a quote can be confirmed. */
    public PaymentsBuilder intentTtl(Duration intentTtl) {
        this.intentTtl = intentTtl;
        return this;
    }

    /** How long a payment must be untouched before recovery continues it. Longer than any provider call. */
    public PaymentsBuilder recoverAfter(Duration recoverAfter) {
        this.recoverAfter = recoverAfter;
        return this;
    }

    /** The wait after each failed return, so one more attempt than there are entries. Then staff take over. */
    public PaymentsBuilder returnRetryAfter(List<Duration> waits) {
        this.returnRetryAfter = List.copyOf(waits);
        return this;
    }

    /** How long a credit may wait for a person, or a transfer for its provider's answer, before it counts as overdue. */
    public PaymentsBuilder reviewWithin(Duration reviewWithin) {
        this.reviewWithin = reviewWithin;
        return this;
    }

    /** How old a payment may be when it is sent, to a first provider or to another. Older ones are given up. */
    public PaymentsBuilder giveUpSendingAfter(Duration giveUpSendingAfter) {
        this.giveUpSendingAfter = giveUpSendingAfter;
        return this;
    }

    /** How long a provider that accepted a payment may take to confirm it. Longer than the slowest batch scheme. */
    public PaymentsBuilder confirmWithin(Duration confirmWithin) {
        this.confirmWithin = confirmWithin;
        return this;
    }

    /** How long a step that waits for no person and no provider may take, retries included, before it counts as stuck. */
    public PaymentsBuilder stuckAfter(Duration stuckAfter) {
        this.stuckAfter = stuckAfter;
        return this;
    }

    /** How long screening or the account directory may take to answer. */
    public PaymentsBuilder lookupTimeout(Duration timeout) {
        this.lookupTimeout = timeout;
        return this;
    }

    /** Hears about every call to a provider, the ledger, screening, and the account directory. */
    public PaymentsBuilder outsideCalls(OutsideCalls observer) {
        this.outsideCalls = observer;
        return this;
    }

    /** Customer accounts so busy that their payments are spread over several places in the index. */
    public PaymentsBuilder hotAccounts(Set<String> accounts) {
        this.hotAccounts = Set.copyOf(accounts);
        return this;
    }

    /** How many outbox deliveries one instance runs at once. */
    public PaymentsBuilder relayConcurrency(int deliveries) {
        this.relayConcurrency = deliveries;
        return this;
    }

    /** How many payments one instance compares with the ledger at once. */
    public PaymentsBuilder ledgerCheckAtOnce(int payments) {
        this.ledgerCheckAtOnce = payments;
        return this;
    }

    /** The scripted schemes of Egypt and South Africa only say that they sent money. A deployment has to bring its own. */
    public PaymentsBuilder withoutDemoReturns() {
        this.demoReturns = false;
        return this;
    }

    /** Replaces the in-memory stores. */
    public PaymentsBuilder stores(PaymentStores stores) {
        this.stores = stores;
        return this;
    }

    public PaymentsBuilder ledger(CoreBankingPort ledger) {
        this.ledger = ledger;
        return this;
    }

    /** Leaves delivery to {@link PaymentsWorkers}, so no request waits for a posting it does not need. */
    public PaymentsBuilder deliverInBackground() {
        this.deliverInBackground = true;
        return this;
    }

    /** A misspelt name would leave the provider on the default limit without anyone noticing. */
    void requireKnownProviders() {
        var unknown = new TreeSet<>(providerLimits.keySet());
        providers.forEach(provider -> unknown.remove(provider.providerCode()));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("limits name unknown providers " + unknown);
        }
    }

    /** Waiting for a slot included. */
    Duration longestProviderCall() {
        return bulkheadTimeout.plus(providerTimeout);
    }

    /** Recovery would otherwise ask about a payment that is still being sent, and be told it does not exist. */
    void requireRecoveryAfterProviders() {
        if (!providerTimeout.isPositive() || recoverAfter.compareTo(longestProviderCall()) <= 0) {
            throw new IllegalArgumentException("recoverAfter " + recoverAfter + " must be longer than a provider call, "
                    + longestProviderCall() + " with the wait for a slot");
        }
    }

    public PaymentsComposition build() {
        return new PaymentsComposition(this);
    }
}
