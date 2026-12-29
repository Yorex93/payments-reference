package com.fintech.payments.load;

import com.fintech.payments.Fixtures;
import com.fintech.payments.FormanceContainer;
import com.fintech.payments.SpannerContainer;
import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.IntStream;

/**
 * Load runs, started with {@code ./gradlew loadTest}. The README lists the scenarios and
 * options. Each step ends by checking the money, because a fast wrong answer is worthless.
 */
public final class LoadTest {
    private static final Duration DATABASE_READ = millis("dbReadMs", 3);
    private static final Duration DATABASE_COMMIT = millis("dbCommitMs", 10);
    private static final Duration LEDGER = millis("ledgerMs", 20);
    private static final Duration PROVIDER = millis("providerMs", 300);
    private static final int PERMITS = Integer.getInteger("permits", PaymentsComposition.DEMO_BULKHEAD_PERMITS);
    private static final int RELAY = Integer.getInteger("relay", PaymentsComposition.DEMO_RELAY_CONCURRENCY);
    private static final int SECONDS = Integer.getInteger("seconds", 10);
    private static final int ACCOUNTS = Integer.getInteger("accounts", 500);
    private static final long FUNDING = 100_000_000;
    private static final Money AMOUNT = new Money(100, Market.NG.currency());

    private LoadTest() {
    }

    public static void main(String[] arguments) {
        Logger.getLogger("").setLevel(Level.SEVERE);
        switch (System.getProperty("scenario", "service")) {
            case "service" -> service(false);
            case "service-formance" -> service(true);
            case "ledger" -> ledger();
            case "everything" -> everything();
            case "outage" -> outage();
            case "http" -> HttpLoad.run(rates("50,100,200,400"), SECONDS);
            default -> throw new IllegalArgumentException("scenario is service, service-formance, http, ledger, outage, or everything");
        }
        System.exit(0); // the containers' client threads would keep the process alive
    }

    /** The service on a database, and optionally a ledger, that have a delay but no limit. */
    private static void service(boolean formance) {
        System.out.printf("provider %d ms with %d permits, relay %d at once, database %d/%d ms, ledger %s%n", PROVIDER.toMillis(), PERMITS, RELAY,
                DATABASE_READ.toMillis(), DATABASE_COMMIT.toMillis(), formance ? "Formance" : LEDGER.toMillis() + " ms");
        header();
        step(20, 3, newStores(), newLedger(formance), true); // warm-up
        for (var rate : rates("50,100,200,400,800")) {
            step(rate, SECONDS, newStores(), newLedger(formance), false);
        }
    }

    /** Spanner emulator and Formance. The emulator runs one write at a time, so this checks correctness, not speed. */
    private static void everything() {
        System.out.println("Spanner emulator and Formance: read this for the money check, not for the speed");
        header();
        for (var rate : rates("2,5,10")) {
            step(rate, SECONDS, PaymentStores.spanner(SpannerContainer.freshDatabase(), Clock.systemUTC()), newLedger(true), false);
        }
    }

    /** A provider accepts payments and confirms none, then recovers. How long until every one of them is settled? */
    private static void outage() {
        var provider = new Provider();
        var ledger = newLedger(false);
        var platform = platform(newStores(), ledger, provider);
        var rate = rates("50")[0];
        provider.silent = true;
        Load.atRate(rate, Duration.ofSeconds(SECONDS), index -> pay(platform, "silent-" + index, index));
        check(count(platform, TransferState.PENDING) > 0, "the outage left nothing open");
        System.out.printf("%d payments are open after %d s without a confirmation; %d new ones a second keep coming%n",
                count(platform, TransferState.PENDING), SECONDS, rate);
        var counted = System.nanoTime();
        platform.scheduler().overdueTransfers();
        System.out.printf("counting what waits for staff took %d ms%n", Duration.ofNanos(System.nanoTime() - counted).toMillis());

        provider.silent = false;
        var back = System.nanoTime();
        var running = new AtomicBoolean(true);
        var jobs = Thread.ofVirtual().start(() -> {
            while (running.get()) {
                platform.scheduler().runStatusChecks(Instant.now());
                platform.workers().relayOutbox();
                Delays.sleep(Duration.ofSeconds(1));
            }
        });
        var during = Load.atRate(rate, Duration.ofSeconds(SECONDS), index -> pay(platform, "later-" + index, index));
        while (count(platform, TransferState.PENDING) > 0) {
            check(Duration.ofNanos(System.nanoTime() - back).toMinutes() < 10, "the backlog does not shrink");
            Delays.sleep(Duration.ofMillis(200));
        }
        System.out.printf("all settled after %d s; new payments meanwhile: p95 %d ms, %d errors%n",
                Duration.ofNanos(System.nanoTime() - back).toSeconds(), during.p95(), during.errors());
        running.set(false);
        join(jobs);
        while (platform.workers().backlog().messages() > 0) {
            platform.workers().relayOutbox();
        }
        check(provider.submissions.values().stream().allMatch(times -> times == 1), "a payment was sent twice");
        var all = platform.transfers().all();
        check(all.stream().allMatch(transfer -> transfer.state() == TransferState.COMPLETED), "not every payment completed");
        check(all.stream().limit(200).allMatch(transfer -> ledger.find(LedgerKeys.post(transfer.id())).isPresent()), "one was never captured");
    }

    private static long count(PaymentsComposition platform, TransferState state) {
        return platform.transfers().all().stream().filter(transfer -> transfer.state() == state).count();
    }

    private static Transfer pay(PaymentsComposition platform, String key, int index) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "load", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "load", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, account(index), Market.NG));
    }

    private static PaymentsComposition platform(PaymentStores stores, CoreBankingPort ledger, Provider provider) {
        return PaymentsComposition.builder()
                .stores(stores)
                .ledger(ledger)
                .deliverInBackground()
                .relayConcurrency(RELAY)
                .bulkhead(PERMITS, PaymentsComposition.DEMO_BULKHEAD_TIMEOUT)
                .provider(provider)
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
    }

    static PaymentStores newStores() {
        return new ModelledDatabase(DATABASE_READ, DATABASE_COMMIT).stores();
    }

    private static CoreBankingPort newLedger(boolean formance) {
        return formance ? fundedFormance() : Delays.before(CoreBankingPort.class, new InMemoryCoreBanking(), method -> LEDGER);
    }

    private static void header() {
        System.out.printf("%8s %12s %8s %8s %8s %10s %9s %13s%n",
                "target/s", "completed/s", "p50 ms", "p95 ms", "p99 ms", "completed", "not paid", "relay behind");
    }

    private static void step(int rate, int seconds, PaymentStores stores, CoreBankingPort ledger, boolean quiet) {
        var provider = new Provider();
        var platform = platform(stores, ledger, provider);
        var states = new ConcurrentHashMap<TransferState, AtomicLong>();
        var completed = ConcurrentHashMap.<UUID>newKeySet();
        var running = new AtomicBoolean(true);
        var worker = Thread.ofVirtual().start(() -> {
            while (running.get()) {
                platform.workers().relayOutbox();
                Delays.sleep(Duration.ofMillis(200));
            }
        });

        var result = Load.atRate(rate, Duration.ofSeconds(seconds), index -> {
            var transfer = pay(platform, "load-" + index, index);
            states.computeIfAbsent(transfer.state(), ignored -> new AtomicLong()).incrementAndGet();
            if (transfer.state() == TransferState.COMPLETED) {
                completed.add(transfer.id());
            }
        });
        var finished = System.nanoTime();
        while (platform.workers().backlog().messages() > 0) {
            Delays.sleep(Duration.ofMillis(20));
        }
        var behind = Duration.ofNanos(System.nanoTime() - finished);
        running.set(false);
        join(worker);

        check(provider.submissions.values().stream().allMatch(times -> times == 1), "a payment was sent twice");
        check(provider.submissions.keySet().containsAll(completed), "a payment completed without being sent");
        completed.stream().limit(200).forEach(id ->
                check(ledger.find(LedgerKeys.post(id)).isPresent(), "a completed payment was never captured"));
        if (ledger instanceof FormanceCoreBanking real) {
            var left = Arrays.stream(range(ACCOUNTS)).mapToLong(index -> real.balance(account(index), AMOUNT.currency())).sum();
            check(left == ACCOUNTS * FUNDING - completed.size() * AMOUNT.amountMinor(), "the balances do not add up");
        }
        if (!quiet) {
            System.out.printf("%8d %12.0f %8d %8d %8d %10d %9d %10d ms%n", rate, completed.size() / result.seconds(),
                    result.p50(), result.p95(), result.p99(), completed.size(),
                    result.requests() - completed.size(), behind.toMillis());
            if (completed.size() < result.requests()) {
                System.out.println("         states returned: " + states);
            }
            if (result.firstError() != null) {
                System.out.println("         " + result.errors() + " errors, first: " + result.firstError());
            }
        }
    }

    /** What Formance manages when money leaves or enters many accounts, or always the same one. */
    private static void ledger() {
        System.out.printf("%-10s %-10s %8s %12s %8s %8s %8s%n", "work", "accounts", "clients", "payments/s", "p50 ms", "p95 ms", "p99 ms");
        var ledger = fundedFormance();
        for (var accounts : new int[] {ACCOUNTS, 1}) {
            ledger("pay out", accounts, index -> {
                var id = UUID.randomUUID();
                ledger.reserveHold(LedgerKeys.hold(id), id, AMOUNT, account(index % accounts));
                ledger.captureHold(LedgerKeys.post(id), id, AMOUNT, null);
            });
            ledger("receive", accounts, index -> {
                var id = UUID.randomUUID();
                ledger.postInboundCredit(LedgerKeys.credit(id), id, AMOUNT, account(index % accounts));
            });
        }
    }

    private static void ledger(String work, int accounts, IntConsumer payment) {
        for (var clients : new int[] {1, 8, 32, 64, 128}) {
            var result = Load.withClients(clients, Math.max(200, clients * 40), payment);
            System.out.printf("%-10s %-10s %8d %12.0f %8d %8d %8d%s%n", work, accounts == 1 ? "one" : accounts, clients,
                    result.perSecond(), result.p50(), result.p95(), result.p99(),
                    result.errors() == 0 ? "" : "  " + result.errors() + " errors, first: " + result.firstError());
        }
    }

    private static FormanceCoreBanking fundedFormance() {
        var ledger = new FormanceCoreBanking(FormanceContainer.url(), "load-" + UUID.randomUUID(), Duration.ofSeconds(30));
        ledger.createLedger();
        Load.withClients(16, ACCOUNTS, index -> {
            var id = UUID.randomUUID();
            ledger.postInboundCredit(LedgerKeys.credit(id), id, new Money(FUNDING, AMOUNT.currency()), account(index));
        });
        return ledger;
    }

    private static String account(int index) {
        return "account-" + index % ACCOUNTS;
    }

    private static int[] range(int size) {
        return IntStream.range(0, size).toArray();
    }

    private static int[] rates(String fallback) {
        return Arrays.stream(System.getProperty("rates", fallback).split(",")).map(String::strip).mapToInt(Integer::parseInt).toArray();
    }

    private static Duration millis(String option, long fallback) {
        return Duration.ofMillis(Long.getLong(option, fallback));
    }

    private static void check(boolean holds, String otherwise) {
        if (!holds) {
            throw new IllegalStateException(otherwise);
        }
    }

    static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Pays after a delay, and remembers what it was asked to send. While silent it only says that it accepted. */
    static final class Provider implements OutboundProviderPort {
        private final Map<UUID, Integer> submissions = new ConcurrentHashMap<>();
        private volatile boolean silent;

        @Override
        public String providerCode() {
            return "load-nip";
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public ProviderOutcome submit(ProviderSubmit request) {
            submissions.merge(request.transferId(), 1, Integer::sum);
            Delays.sleep(PROVIDER);
            return silent ? new ProviderOutcome.Accepted("load-ref") : new ProviderOutcome.Succeeded("load-" + request.attemptId());
        }

        @Override
        public ProviderOutcome statusQuery(ProviderStatusQuery query) {
            Delays.sleep(PROVIDER);
            return silent ? new ProviderOutcome.Accepted("load-ref") : new ProviderOutcome.Succeeded("load-" + query.providerReference());
        }
    }
}
