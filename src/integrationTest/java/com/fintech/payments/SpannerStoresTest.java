package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.projection.CustomerPaymentQuery;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.MegaMerchantShards;
import com.fintech.payments.roles.DemoPlatform;
import com.fintech.payments.roles.LedgerCheck;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.routing.RoutingDecision;
import com.fintech.payments.routing.RoutingStrategy;
import com.fintech.payments.routing.RuleLevel;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Change;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.OptimisticLockException;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.Statement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fintech.payments.ports.ProviderMessageLog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The stores and the command runner on a Spanner emulator, with the schema that would be deployed. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerStoresTest {
    private static final Money AMOUNT = new Money(12_345, Market.NG.currency());
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);
    private static final Caller CALLER = new Caller(new Principal.ApiClient("demo-caller"), "demo-trace", UUID.randomUUID());
    private static final RoutingDecision ROUTE = new RoutingDecision(
            UUID.randomUUID(), "demo-ng-nip", RoutingStrategy.PRIORITY, RuleLevel.DEFAULT, 1, List.of("demo-ng-nip", "demo-ng-other"));

    private static DatabaseClient database;
    private static PaymentStores stores;
    private static Commands commands;

    @BeforeAll
    static void open() {
        database = SpannerContainer.freshDatabase();
        stores = PaymentStores.spanner(database, Clock.systemUTC());
        commands = new Commands(new DomainRegistry()
                .register(PaymentIntent.class, stores.intents())
                .register(Transfer.class, stores.transfers())
                .register(IncomingCredit.class, stores.credits())
                .register(InternalCredit.class, stores.internalCredits()),
                stores.transactions(), stores.outbox(), stores.commandLog(), List.of());
    }

    @Test
    void theLatestChangeDecidesWhetherAProviderIsStopped() {
        var switches = stores.providerSwitches();
        switches.record("demo-a", true, "demo-officer", "DEMO");
        switches.record("demo-b", true, "demo-officer", "DEMO");
        switches.record("demo-a", false, "demo-officer", "DEMO");

        assertEquals(Set.of("demo-b"), switches.stopped());
    }

    @Test
    void aLedgerDifferenceIsOpenUntilItIsGoneOrExplained() {
        var differences = stores.ledgerDifferences();
        var repaired = UUID.randomUUID();
        var explained = UUID.randomUUID();
        differences.found(repaired, LedgerDifferences.Kind.TRANSFER, "demo");
        differences.found(repaired, LedgerDifferences.Kind.TRANSFER, "demo");
        differences.found(explained, LedgerDifferences.Kind.CREDIT, "demo");
        assertEquals(2, differences.count());

        differences.gone(repaired);
        assertTrue(differences.settle(explained, "demo", "demo-officer", "demo"));
        assertFalse(differences.settle(explained, "demo", "demo-officer", "demo"));
        assertEquals(List.of(), differences.open(10));

        differences.found(repaired, LedgerDifferences.Kind.TRANSFER, "again");
        differences.found(explained, LedgerDifferences.Kind.CREDIT, "again");
        assertEquals(List.of("again"), differences.open(10).stream().map(LedgerDifferences.Difference::what).toList());
        differences.gone(repaired);
    }

    @Test
    void aJobGoesOnWhereItEndedAndRunsOnce() {
        var jobs = stores.jobPositions();
        assertEquals(Optional.of(NOW), jobs.begin("demo-job", "a", Duration.ofMinutes(5), NOW));
        assertEquals(Optional.empty(), jobs.begin("demo-job", "b", Duration.ofMinutes(5), NOW));
        jobs.failed("demo-job", "a");
        assertEquals(Optional.of(NOW), jobs.begin("demo-job", "b", Duration.ofMinutes(5), NOW));
        jobs.done("demo-job", "a", NOW.plusSeconds(1)); // not its job any more
        jobs.done("demo-job", "b", NOW.plusSeconds(60));

        assertEquals(Optional.of(NOW.plusSeconds(60)), jobs.begin("demo-job", "a", Duration.ofMinutes(5), NOW));
    }

    @Test
    void howFarAJobHasComeIsKnownOnceItHasFinished() {
        var jobs = stores.jobPositions();
        assertEquals(Optional.empty(), jobs.position("demo-new-job"));
        jobs.begin("demo-new-job", "a", Duration.ofMinutes(5), NOW);
        assertEquals(Optional.empty(), jobs.position("demo-new-job"));

        jobs.done("demo-new-job", "a", NOW);

        assertEquals(Optional.of(NOW), jobs.position("demo-new-job"));
    }

    @Test
    void anExplanationCoversOnlyWhatWasExplained() {
        var differences = stores.ledgerDifferences();
        var id = UUID.randomUUID();
        assertFalse(differences.reopen(id, "a fee"), "nobody knows this payment");
        differences.found(id, LedgerDifferences.Kind.TRANSFER, "a fee");
        differences.settle(id, "a fee", "demo-officer", "agreed with finance");
        assertFalse(differences.reopen(id, "a fee"));
        assertEquals(0, differences.count());

        assertTrue(differences.reopen(id, "lacks a posting"));

        assertEquals(List.of("lacks a posting"), differences.open(10).stream().map(LedgerDifferences.Difference::what).toList());
        try (var row = database.singleUse().executeQuery(Statement.newBuilder(
                "SELECT settled_note FROM ledger_differences WHERE payment_id = @id").bind("id").to(id.toString()).build())) {
            assertTrue(row.next());
            assertEquals("demo-officer: agreed with finance", row.getString("settled_note"));
        }
        assertThrows(LedgerDifferences.ChangedSinceReadException.class,
                () -> differences.settle(id, "a fee", "demo-officer", "read before it changed"));
        assertEquals(1, differences.count());
        differences.settle(id, "lacks a posting", "demo-officer", "posted by hand");
        differences.gone(id);
        differences.found(id, LedgerDifferences.Kind.TRANSFER, "lacks a posting");
        assertEquals(1, differences.count(), "it had agreed in between");
        differences.gone(id);
    }

    @Test
    void anOpenDifferenceSaysWhatIsWrongNow() {
        var differences = stores.ledgerDifferences();
        var id = UUID.randomUUID();
        differences.found(id, LedgerDifferences.Kind.TRANSFER, "could not be read");
        differences.found(id, LedgerDifferences.Kind.TRANSFER, "lacks a posting");

        assertEquals(List.of("lacks a posting"), differences.open(10).stream()
                .filter(open -> open.paymentId().equals(id)).map(LedgerDifferences.Difference::what).toList());
        differences.gone(id);
    }

    @Test
    void aProviderMessageIsKeptAsItCame() {
        var message = new ProviderMessageLog.Message(UUID.randomUUID(), "/callbacks/inbound", "{ not json \u00e9", "demo-correlation");
        stores.providerMessages().received(message);

        try (var row = database.singleUse().executeQuery(Statement.of("SELECT body, correlation_id FROM provider_messages WHERE path = '/callbacks/inbound'"))) {
            assertTrue(row.next());
            assertEquals(message.body(), row.getString("body"));
            assertEquals(message.correlationId(), row.getString("correlation_id"));
        }
    }

    @Test
    void aRefusedProviderMessageWaitsUntilItIsHandled() {
        var log = stores.providerMessages();
        var message = new ProviderMessageLog.Message(UUID.randomUUID(), "/callbacks/refused", "{}", "demo-correlation");
        log.received(message);
        log.refused(message.id(), 404);

        assertEquals(1, log.countRefused());
        assertEquals(message, log.refused(10).getFirst().message());
        assertEquals(404, log.refused(10).getFirst().status());
        assertTrue(log.handled(message.id(), "demo-officer", "demo-note"));
        assertFalse(log.handled(message.id(), "demo-officer", "demo-note"));
        assertEquals(List.of(), log.refused(10));
    }

    /** Somebody copies these at three in the morning. */
    @Test
    void theQueriesInTheRunbookRun() throws Exception {
        var blocks = Pattern.compile("```sql\\n(.*?)```", Pattern.DOTALL).matcher(Files.readString(Path.of("docs/operations.md")));
        var queries = 0;
        while (blocks.find()) {
            for (var query : blocks.group(1).split(";")) {
                if (query.isBlank()) {
                    continue;
                }
                try (var rows = database.singleUse().executeQuery(Statement.newBuilder(query)
                        .bind("id").to("demo").bind("correlation_id").to("demo").build())) {
                    assertFalse(rows.next());
                }
                queries++;
            }
        }
        assertTrue(queries >= 2);
    }

    @Test
    void aTransferSurvivesEveryStep() {
        var transfer = saved(received());
        transfer = saved(transfer.validate(NOW));
        transfer = saved(transfer.reserveFunds(NOW));
        transfer = saved(transfer.beginAttempt(ROUTE, NOW));
        transfer = saved(outcome(transfer, new ProviderOutcome.Failed(false, "DECLINED")));
        transfer = saved(transfer.beginAttempt(ROUTE, NOW));
        transfer = saved(outcome(transfer, new ProviderOutcome.Unknown("TIMEOUT")));
        transfer = saved(outcome(transfer, new ProviderOutcome.Accepted("ack")));
        transfer = saved(outcome(transfer, new ProviderOutcome.Succeeded("done")));

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(2, transfer.attempts().size());
        assertEquals(transfer, stores.transfers().findByIdempotency("demo-caller", transfer.idempotencyKey()).orElseThrow());
        assertEquals(transfer, stores.transfers().findByProviderReference(transfer.providerReference()).orElseThrow());
        assertEquals(transfer.version() + 1, count("domain_events", transfer.id()));
    }

    @Test
    void oldOpenTransfersAndDisputesAreFound() {
        var old = sent(NOW.minus(Duration.ofDays(9)));
        var recent = sent(NOW);
        var failed = saved(outcome(sent(NOW), new ProviderOutcome.Failed(false, "DECLINED")));
        var gone = saved(failed.fail("DECLINED", NOW));
        assertFalse(disputed().contains(gone.id()));

        var disputed = saved(gone.dispute(gone.latestAttempt().id(), new ProviderOutcome.Succeeded("late"), "late", NOW));

        assertEquals(disputed, stores.transfers().get(gone.id()));
        assertTrue(disputed().contains(gone.id()));
        var waiting = new ArrayList<UUID>();
        stores.transfers().eachOpenSince(EnumSet.of(TransferState.SUBMITTED), NOW.minus(Duration.ofDays(8)), transfer -> waiting.add(transfer.id()));
        assertEquals(List.of(old), loaded(each -> stores.transfers().eachIdleTransfer(EnumSet.of(TransferState.SUBMITTED), NOW, each), old.id()),
                "whole, with its attempts");
        assertTrue(waiting.contains(old.id()));
        assertFalse(waiting.contains(recent.id()));

        saved(disputed.resolveDispute(disputed.latestAttempt().id(), true, "statement", NOW));
        assertFalse(disputed().contains(gone.id()));
    }

    private static List<Transfer> loaded(Consumer<Consumer<Transfer>> query, UUID id) {
        var found = new ArrayList<Transfer>();
        query.accept(transfer -> {
            if (transfer.id().equals(id)) {
                found.add(transfer);
            }
        });
        return found;
    }

    private static List<UUID> disputed() {
        var found = new ArrayList<UUID>();
        stores.transfers().eachDisputed(transfer -> found.add(transfer.id()));
        return found;
    }

    private static Transfer sent(Instant createdAt) {
        var transfer = saved(Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey(UUID.randomUUID().toString()),
                Market.NG, "API", TransferProfile.CUSTOMER, AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "demo-source", Fixtures.stamp(Market.NG), createdAt));
        return saved(saved(saved(transfer.validate(NOW)).reserveFunds(NOW)).beginAttempt(ROUTE, NOW));
    }

    @Test
    void everyKindOfDestinationIsStored() {
        var bank = new InstitutionId("demo-bank");
        for (var destination : List.of(
                new Destination.NigerianBankAccount(bank, "0001112223"),
                new Destination.KenyanMpesaWallet(bank, "254700000001"),
                new Destination.KenyanPaybill(bank, "888880", "acc-1"),
                new Destination.KenyanTill(bank, "777"),
                new Destination.EgyptianIban(bank, "EG380019000500000000263180002"),
                new Destination.EgyptianIpa(bank, "someone@demo"),
                new Destination.SouthAfricanShapId(bank, "+27-demo"),
                new Destination.SouthAfricanBankAccount(bank, "4455", "250655"))) {
            var market = destination.market();
            var intent = PaymentIntent.prepare(market, "demo-caller", new Money(10, market.currency()), destination,
                    "API", Fixtures.stamp(market), true, NOW, NOW.plusSeconds(60)).state();
            var stored = PaymentIntent.prepare(market, "demo-caller", intent.amount(), destination,
                    "API", intent.stamp(), true, NOW, NOW.plusSeconds(60));
            run(uow -> uow.save(stored));
            assertEquals(stored.state(), stores.intents().get(stored.state().id()));
            run(uow -> uow.save(stored.state().confirm(UUID.randomUUID(), NOW)));
            assertEquals(1, stores.intents().get(stored.state().id()).version());
        }
    }

    @Test
    void anIncomingCreditSurvivesAcceptanceAndReturn() {
        var account = new ResolvedAccount("terminal", "beneficiary",
                new DestinationPolicy("POS_TERMINAL", "owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "settlement"));
        var ref = UUID.randomUUID().toString();
        var credit = savedCredit(IncomingCredit.receive(Market.NG, "POS", "demo-pos", ref, AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "terminal", Fixtures.stamp(Market.NG), NOW));
        credit = savedCredit(credit.enterScreening(account, NOW));
        credit = savedCredit(credit.awaitAcceptance(NOW.plusSeconds(60), "escrow:1", NOW));
        assertTrue(ids(each -> stores.credits().eachOverdue(NOW.plusSeconds(60), each)).contains(credit.id()));
        assertFalse(ids(each -> stores.credits().eachOverdue(NOW.plusSeconds(59), each)).contains(credit.id()));
        assertTrue(ids(each -> stores.credits().eachIdle(Set.of(IncomingCreditState.AWAITING_ACCEPTANCE), NOW, each)).contains(credit.id()));
        assertFalse(ids(each -> stores.credits().eachIdle(Set.of(IncomingCreditState.SCREENING), NOW, each)).contains(credit.id()));
        credit = savedCredit(credit.accept("demo-merchant", NOW));
        credit = savedCredit(credit.beginReturn("wrong amount", NOW));
        credit = savedCredit(credit.markReturnSubmitted("NG_TRANSFER", UUID.randomUUID(), "demo-message", "sent", NOW));

        assertEquals(credit, stores.credits().findByIngress("demo-pos", ref).orElseThrow());
    }

    @Test
    void aHeldCreditAndItsRetriedReturnSurvive() {
        var account = new ResolvedAccount("personal", "beneficiary",
                new DestinationPolicy("PERSONAL", "owner", AcceptanceRequirement.NONE, "settlement"));
        var ref = UUID.randomUUID().toString();
        var credit = savedCredit(IncomingCredit.receive(Market.NG, "POS", "demo-pos", ref, AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "personal", Fixtures.stamp(Market.NG), NOW));
        credit = savedCredit(credit.enterScreening(account, NOW));
        credit = savedCredit(credit.block("escrow:1", NOW));
        assertTrue(ids(each -> stores.credits().eachIdle(Set.of(IncomingCreditState.BLOCKED), NOW, each)).contains(credit.id()));
        var blocked = new ArrayList<IncomingCredit>();
        stores.credits().eachIdleCredit(Set.of(IncomingCreditState.BLOCKED), NOW, blocked::add);
        assertTrue(blocked.contains(credit));
        credit = savedCredit(credit.beginReturn("staff decision", NOW));
        credit = savedCredit(credit.markReturnFailed("NG_TRANSFER", UUID.randomUUID(), null, NOW.plusSeconds(900), NOW));
        assertEquals(credit, stores.credits().get(credit.id()));
        credit = savedCredit(credit.retryReturn(NOW));

        assertEquals(credit, stores.credits().get(credit.id()));
        assertEquals(2, credit.creditReturn().attempts());

        var older = credit.creditReturn().payouts().all().getFirst().transferId();
        credit = savedCredit(credit.sendReturn(NOW));
        credit = savedCredit(credit.markReturnSubmitted("NG_TRANSFER", UUID.randomUUID(), null, null, NOW));
        credit = savedCredit(credit.notePaid(older, NOW));
        assertEquals(credit, stores.credits().get(credit.id()));
        assertEquals(2, credit.creditReturn().payouts().all().size());
    }

    /** Written by the release before this one, which kept the latest payout only. */
    @Test
    void aReturnFromBeforePayoutsWereListedStillKnowsItsLatest() {
        var account = new ResolvedAccount("personal", "beneficiary",
                new DestinationPolicy("PERSONAL", "owner", AcceptanceRequirement.NONE, "settlement"));
        var credit = savedCredit(IncomingCredit.receive(Market.NG, "POS", "demo-pos", UUID.randomUUID().toString(), AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "personal", Fixtures.stamp(Market.NG), NOW));
        credit = savedCredit(credit.enterScreening(account, NOW));
        credit = savedCredit(credit.block("escrow:1", NOW));
        credit = savedCredit(credit.beginReturn("staff decision", NOW));
        credit = savedCredit(credit.markReturnFailed("NG_TRANSFER", UUID.randomUUID(), null, null, NOW));
        var id = credit.id().toString();
        database.readWriteTransaction().run(transaction -> transaction.executeUpdate(Statement.newBuilder(
                "UPDATE credit_returns SET payouts = NULL WHERE credit_id = @id").bind("id").to(id).build()));

        assertEquals(credit, stores.credits().get(credit.id()));
    }

    @Test
    void openWorkIsFoundAndFinishedWorkIsNot() {
        var open = saved(received());
        open = saved(open.validate(NOW));
        var done = saved(saved(received()).reject("SCREENING", NOW));

        var states = Set.of(TransferState.VALIDATED, TransferState.UNKNOWN);
        assertTrue(ids(each -> stores.transfers().eachIdle(states, NOW, each)).contains(open.id()));
        assertFalse(ids(each -> stores.transfers().eachIdle(states, NOW, each)).contains(done.id()));
        assertFalse(ids(each -> stores.transfers().eachIdle(states, NOW.minusSeconds(1), each)).contains(open.id()));

        var changed = new ArrayList<Transfer>();
        stores.transfers().eachUpdatedSince(NOW, changed::add);
        assertTrue(changed.containsAll(List.of(open, done)));
        stores.transfers().eachUpdatedSince(NOW.plusSeconds(1), transfer -> fail("nothing changed later"));
    }

    /** Written by the next release, before a roll-back. The jobs still do their work for all the others. */
    @Test
    void aPaymentThatCannotBeReadDoesNotHideTheOthers() {
        var first = saved(received());
        var damaged = saved(received());
        var last = saved(received());
        setState(damaged, "FROM_THE_NEXT_RELEASE");
        try {
            var seen = new HashSet<UUID>();
            assertThrows(IllegalStateException.class,
                    () -> stores.transfers().eachUpdatedSince(NOW, transfer -> seen.add(transfer.id())), "the job has to know that it is not done");

            assertTrue(seen.containsAll(List.of(first.id(), last.id())), seen.toString());
        } finally {
            setState(damaged, damaged.state().name());
        }
    }

    /** The transfers cannot all be read, and the credits have nothing to do with that. */
    @Test
    void aTransferThatCannotBeReadDoesNotKeepTheCreditsFromTheJobs() {
        var damaged = saved(received());
        var credit = savedCredit(IncomingCredit.receive(Market.NG, "VIRTUAL_ACCOUNT", "demo-va", UUID.randomUUID().toString(), AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "va", Fixtures.stamp(Market.NG), NOW));
        credit = savedCredit(credit.enterScreening(new ResolvedAccount("va", "beneficiary",
                new DestinationPolicy("VIRTUAL_ACCOUNT", "owner", AcceptanceRequirement.NONE, "settlement")), NOW));
        var id = savedCredit(credit.credit(NOW)).id();
        var platform = DemoPlatform.builder().stores(stores).deliverInBackground().build();
        var emptyLedger = new LedgerCheck(stores.transfers(), stores.credits(), stores.internalCredits(), platform.outbound(), new InMemoryCoreBanking(),
                stores.ledgerDifferences(), 4);
        setState(damaged, "FROM_THE_NEXT_RELEASE");
        try {
            assertThrows(IllegalStateException.class, () -> emptyLedger.compare(NOW, NOW, () -> { }));
            assertThrows(IllegalStateException.class, () -> platform.scheduler().repairCustomerPayments(NOW));

            assertTrue(stores.ledgerDifferences().open(1_000).stream().anyMatch(open -> open.paymentId().equals(id)), "not compared");
            assertTrue(platform.customerPayments().find(new CustomerPaymentKey(id, CustomerPaymentLeg.CREDIT)).isPresent(), "not repaired");
        } finally {
            setState(damaged, damaged.state().name());
            stores.ledgerDifferences().open(1_000).forEach(open -> stores.ledgerDifferences().gone(open.paymentId()));
        }
    }

    private void setState(Transfer transfer, String state) {
        database.readWriteTransaction().run(transaction -> transaction.executeUpdate(Statement.newBuilder(
                "UPDATE transfers SET state = @state WHERE transfer_id = @id").bind("state").to(state).bind("id").to(transfer.id().toString()).build()));
    }

    @Test
    void aPendingTransferIsDueOnlyWhenItsCheckTimeHasCome() {
        var transfer = saved(saved(saved(received()).validate(NOW)).reserveFunds(NOW));
        transfer = saved(transfer.beginAttempt(ROUTE, NOW));
        var pending = saved(outcome(transfer, new ProviderOutcome.Accepted("ack")));

        assertFalse(ids(each -> stores.transfers().eachDueForStatusCheck(NOW, each)).contains(pending.id()));
        assertTrue(ids(each -> stores.transfers().eachDueForStatusCheck(pending.nextStatusCheckAt(), each)).contains(pending.id()));
    }

    @Test
    void whatIsLongestDueIsAskedFirstAndEachProviderIsKnown() {
        var due = new ArrayList<UUID>();
        for (var minutes : List.of(2, 3, 1)) {
            var transfer = saved(saved(saved(received()).validate(NOW)).reserveFunds(NOW));
            transfer = saved(transfer.beginAttempt(ROUTE, NOW));
            due.add(saved(transfer.recordOutcome(transfer.latestAttempt().id(), new ProviderOutcome.Accepted("ack"),
                    NOW.minus(Duration.ofMinutes(minutes)))).id());
        }

        var asked = ids(each -> stores.transfers().eachDueForStatusCheck(NOW, each));
        asked.retainAll(due);

        assertEquals(List.of(due.get(1), due.get(0), due.get(2)), asked);
        assertEquals(Map.of(due.getFirst(), stores.transfers().get(due.getFirst()).latestAttempt().providerCode()),
                stores.transfers().providersToAsk(List.of(due.getFirst(), saved(received()).id())));
    }

    @Test
    void twoWritersOfOneVersionCannotBothWin() throws Exception {
        var transfer = saved(received());
        var results = race(8, () -> commands.run(Command.named("Validate", (caller, params, uow) -> {
            var current = stores.transfers().get(transfer.id());
            if (current.state() != TransferState.RECEIVED) {
                return false;
            }
            uow.save(current.validate(NOW));
            return true;
        }), null, CALLER));

        assertEquals(1, results.stream().filter(won -> won).count());
        assertEquals(1, stores.transfers().get(transfer.id()).version());
        assertEquals(2, count("domain_events", transfer.id()));
    }

    @Test
    void aStaleVersionIsReportedAsAConflict() {
        var transfer = saved(received());
        saved(transfer.validate(NOW));

        var conflict = assertThrows(OptimisticLockException.class, () -> stores.transactions().inTransaction(
                () -> Fixtures.inCommand(() -> stores.transfers().update(transfer.reject("late", NOW), 0))));
        assertEquals(1, conflict.actualVersion());
    }

    @Test
    void oneIdempotencyKeyCreatesOneTransfer() throws Exception {
        var key = UUID.randomUUID().toString();
        var ids = race(8, () -> commands.run(Command.named("Create", (caller, params, uow) ->
                stores.transfers().findByIdempotency("demo-caller", new IdempotencyKey(key))
                        .orElseGet(() -> uow.save(received(key))).id()), null, CALLER));

        assertEquals(1, Set.copyOf(ids).size());
    }

    @Test
    void aFailureInsideTheTransactionStoresNothing() {
        var change = received();
        assertThrows(IllegalStateException.class, () -> run(uow -> {
            uow.save(change);
            uow.enqueue(new OutboxIntent.CaptureHold(change.state().id(), AMOUNT, null, "demo-rolled-back"));
            throw new IllegalStateException("demo");
        }));
        assertThrows(RuntimeException.class, () -> stores.transactions().inTransaction(() -> {
            Fixtures.inCommand(() -> stores.transfers().insert(change));
            throw new IllegalStateException("demo");
        }));

        assertThrows(IllegalArgumentException.class, () -> stores.transfers().get(change.state().id()));
        assertEquals(0, count("domain_events", change.state().id()));
    }

    @Test
    void theAuditTrailSaysWhoAskedAndWhy() {
        var transfer = saved(received());
        try (var row = database.singleUse().executeQuery(Statement.newBuilder(
                "SELECT type, principal_kind, principal_id, correlation_id, causation_id, command_id, body, committed_at"
                        + " FROM domain_events WHERE aggregate_id = @id").bind("id").to(transfer.id().toString()).build())) {
            assertTrue(row.next());
            assertEquals("transfer.received", row.getString("type"));
            assertEquals("caller", row.getString("principal_kind"));
            assertEquals("demo-caller", row.getString("principal_id"));
            assertEquals("demo-trace", row.getString("correlation_id"));
            assertEquals(CALLER.causationId().toString(), row.getString("causation_id"));
            assertTrue(row.getJson("body").contains("12345"));
            assertTrue(stores.commandLog().committed(UUID.fromString(row.getString("command_id"))));
        }
        assertFalse(stores.commandLog().committed(UUID.randomUUID()));
    }

    @Test
    void aBookTransferCreditIsStoredOnce() {
        var source = UUID.randomUUID();
        var credit = InternalCredit.record(source, AMOUNT, Market.NG, "recipient", NOW);
        run(uow -> uow.save(credit));
        assertEquals(credit.state(), stores.internalCredits().findBySourceTransfer(source).orElseThrow());
        assertThrows(IllegalStateException.class,
                () -> run(uow -> uow.save(InternalCredit.record(source, AMOUNT, Market.NG, "recipient", NOW))));
    }

    @Test
    void theFeedPagesThroughTiesWithoutGapsAndIgnoresLateUpdates() {
        var account = "account-" + UUID.randomUUID();
        var rows = IntStream.range(0, 25).mapToObj(index -> payment(account, NOW.minusSeconds(index / 5), 2, 0)).toList();
        rows.forEach(row -> assertTrue(stores.customerPayments().upsert(row)));
        assertFalse(stores.customerPayments().upsert(rows.getFirst()));
        var bothLegs = new CustomerPayment(rows.getFirst().paymentId(), CustomerPaymentLeg.CREDIT, account,
                CustomerPaymentSource.INTERNAL_TRANSFER, CustomerPaymentStatus.COMPLETED, AMOUNT, Market.NG, 1, 0, NOW, NOW);
        assertTrue(stores.customerPayments().upsert(bothLegs));

        assertEquals(26, pages(account, new MegaMerchantShards()).stream().map(CustomerPayment::key).distinct().count());
    }

    @Test
    void aBusyMerchantsShardsMergeIntoOneFeed() {
        var account = "merchant-" + UUID.randomUUID();
        var shards = new MegaMerchantShards();
        shards.flag(account);
        for (var index = 0; index < 30; index++) {
            var plain = payment(account, NOW.minusSeconds(index), 1, 0);
            stores.customerPayments().upsert(new CustomerPayment(plain.paymentId(), plain.leg(), account, plain.source(), plain.status(),
                    AMOUNT, Market.NG, 1, shards.shardFor(account, plain.paymentId()), plain.createdAt(), NOW));
        }
        var feed = pages(account, shards);
        assertEquals(30, feed.size());
        assertEquals(feed.stream().map(CustomerPayment::createdAt).sorted(Comparator.reverseOrder()).toList(),
                feed.stream().map(CustomerPayment::createdAt).toList());
    }

    private static List<CustomerPayment> pages(String account, MegaMerchantShards shards) {
        var query = new CustomerPaymentQuery(stores.customerPayments(), shards);
        var all = new ArrayList<CustomerPayment>();
        String cursor = null;
        do {
            var page = query.page(account, cursor, 4);
            all.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor != null);
        return all;
    }

    private static List<UUID> ids(Consumer<Consumer<UUID>> query) {
        var ids = new ArrayList<UUID>();
        query.accept(ids::add);
        return ids;
    }

    private static CustomerPayment payment(String account, Instant createdAt, long version, int shard) {
        return new CustomerPayment(UUID.randomUUID(), CustomerPaymentLeg.DEBIT, account, CustomerPaymentSource.TRANSFER,
                CustomerPaymentStatus.COMPLETED, AMOUNT, Market.NG, version, shard, createdAt, NOW);
    }

    private static Change<Transfer> outcome(Transfer transfer, ProviderOutcome outcome) {
        return transfer.recordOutcome(transfer.latestAttempt().id(), outcome, NOW);
    }

    private static Change<Transfer> received() {
        return received(UUID.randomUUID().toString());
    }

    private static Change<Transfer> received(String key) {
        return Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey(key), Market.NG, "API", TransferProfile.CUSTOMER,
                AMOUNT, new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "source", Fixtures.stamp(Market.NG), NOW);
    }

    private static Transfer saved(Change<Transfer> change) {
        run(uow -> uow.save(change));
        var stored = stores.transfers().get(change.state().id());
        assertEquals(change.state(), stored);
        return stored;
    }

    private static IncomingCredit savedCredit(Change<IncomingCredit> change) {
        run(uow -> uow.save(change));
        var stored = stores.credits().get(change.state().id());
        assertEquals(change.state(), stored);
        return stored;
    }

    private static void run(Consumer<UnitOfWork> work) {
        commands.run(Command.named("DemoCommand", (caller, params, uow) -> {
            work.accept(uow);
            return null;
        }), null, CALLER);
    }

    private static long count(String table, UUID aggregate) {
        try (var rows = database.singleUse().executeQuery(Statement.newBuilder(
                "SELECT COUNT(*) FROM " + table + " WHERE aggregate_id = @id").bind("id").to(aggregate.toString()).build())) {
            rows.next();
            return rows.getLong(0);
        }
    }

    private static <T> List<T> race(int racers, Callable<T> work) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<T>();
            for (var future : executor.invokeAll(IntStream.range(0, racers).mapToObj(index -> work).toList())) {
                results.add(future.get());
            }
            return results;
        }
    }
}
