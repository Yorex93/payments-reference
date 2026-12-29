package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.runtime.UnitOfWork;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.TransferProfile;
import com.google.cloud.Timestamp;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeout;

/** What staff and the alerts look at must not take longer with every payment that was ever made. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerManyRowsTest {
    private static final int FINISHED = 4_000;
    private static final int WAITING = 1_000;
    private static final Duration SOON = Duration.ofSeconds(4);
    private static final Money AMOUNT = new Money(1_000, Market.NG.currency());
    private static final Destination PARTY = new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223");
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

    private DatabaseClient database;
    private PaymentStores stores;
    private Commands commands;

    @BeforeEach
    void open() {
        database = SpannerContainer.freshDatabase();
        stores = PaymentStores.spanner(database, Clock.systemUTC());
        commands = new Commands(new DomainRegistry().register(Transfer.class, stores.transfers()).register(IncomingCredit.class, stores.credits()),
                stores.transactions(), stores.outbox(), stores.commandLog(), List.of());
    }

    @Test
    void theTransfersThatWaitAreFoundAmongManyFinishedOnes() {
        var transfer = Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey("demo-key"), Market.NG, "API",
                TransferProfile.CUSTOMER, AMOUNT, PARTY, "demo-source", Fixtures.stamp(Market.NG), NOW);
        run(uow -> uow.save(transfer));
        var row = only("transfers");
        var ids = Set.of("transfer_id", "idempotency_key", "provider_reference", "payment_intent_id");
        copies(row, "transfers", ids, "COMPLETED", FINISHED);
        copies(row, "transfers", ids, "SUBMITTED", WAITING);
        var states = Set.of(TransferState.SUBMITTED);

        assertEquals(WAITING, counted(count -> stores.transfers().eachIdleTransfer(states, NOW, each -> count.run())));
        assertEquals(WAITING, counted(count -> stores.transfers().eachOpenSince(states, NOW, each -> count.run())));
        assertEquals(0, counted(count -> stores.transfers().eachIdleTransfer(states, NOW.minusSeconds(1), each -> count.run())));
    }

    @Test
    void theDisputedTransfersAreFoundAmongManyFinishedOnes() {
        var transfer = Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey("demo-key"), Market.NG, "API",
                TransferProfile.CUSTOMER, AMOUNT, PARTY, "demo-source", Fixtures.stamp(Market.NG), NOW);
        run(uow -> uow.save(transfer));
        var made = copies(only("transfers"), "transfers",
                Set.of("transfer_id", "idempotency_key", "provider_reference", "payment_intent_id"), "COMPLETED", FINISHED);
        var attempts = new ArrayList<Mutation>();
        for (var id : made.subList(0, WAITING)) {
            attempts.add(Mutation.newInsertBuilder("transfer_attempts").set("transfer_id").to(id)
                    .set("attempt_id").to(UUID.randomUUID().toString()).set("sequence").to(1).set("provider_code").to("demo-ng-nip")
                    .set("state").to("DISPUTED").set("created_at").to(timestamp()).set("updated_at").to(timestamp()).build());
        }
        database.write(attempts);

        assertEquals(WAITING, counted(count -> stores.transfers().eachDisputed(each -> count.run())));
    }

    @Test
    void theCreditsThatWaitAreFoundAmongManyFinishedOnes() {
        var credit = IncomingCredit.receive(Market.NG, "VIRTUAL_ACCOUNT", "demo-provider", "demo-ref", AMOUNT, PARTY, "demo-account",
                Fixtures.stamp(Market.NG), NOW);
        run(uow -> uow.save(credit));
        var row = only("incoming_credits");
        var ids = Set.of("credit_id", "provider_ref");
        copies(row, "incoming_credits", ids, "RETURNED", FINISHED);
        copies(row, "incoming_credits", ids, "RECEIVED", WAITING);

        assertEquals(WAITING + 1, counted(count -> stores.credits().eachIdleCredit(Set.of(IncomingCreditState.RECEIVED), NOW, each -> count.run())));
    }

    private static int counted(Consumer<Runnable> query) {
        var count = new AtomicInteger();
        assertTimeout(SOON, () -> query.accept(count::incrementAndGet));
        return count.get();
    }

    private void run(Consumer<UnitOfWork> work) {
        commands.run(Command.named("DemoCommand", (caller, params, uow) -> {
            work.accept(uow);
            return null;
        }), null, new Caller(new Principal.ApiClient("demo-caller"), "demo-trace", UUID.randomUUID()));
    }

    private Struct only(String table) {
        try (var rows = database.singleUse().executeQuery(Statement.of("SELECT * FROM " + table))) {
            rows.next();
            return rows.getCurrentRowAsStruct();
        }
    }

    private static Timestamp timestamp() {
        return Timestamp.ofTimeMicroseconds(ChronoUnit.MICROS.between(Instant.EPOCH, NOW));
    }

    /** @return the ids of new transfers */
    private List<String> copies(Struct row, String table, Set<String> unique, String state, int count) {
        var made = new ArrayList<String>();
        var batch = new ArrayList<Mutation>();
        for (var index = 1; index <= count; index++) {
            var copy = Mutation.newInsertBuilder(table);
            for (var field : row.getType().getStructFields()) {
                var column = field.getName();
                if (column.equals("open_state") || column.equals("update_shard")) {
                    continue; // the database works these out
                }
                if (unique.contains(column)) {
                    var id = UUID.randomUUID().toString();
                    copy.set(column).to(id);
                    if (column.equals("transfer_id")) {
                        made.add(id);
                    }
                } else if (column.equals("state")) {
                    copy.set(column).to(state);
                } else {
                    copy.set(column).to(row.getValue(column));
                }
            }
            batch.add(copy.build());
            if (batch.size() == 500 || index == count) {
                database.write(batch);
                batch.clear();
            }
        }
        return made;
    }
}
