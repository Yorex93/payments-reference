package com.fintech.payments;

import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.runtime.Command;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.DomainRegistry;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.CommitUnknownException;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.ErrorCode;
import com.google.cloud.spanner.SpannerExceptionFactory;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.TransactionRunner;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A commit whose answer gets lost: it happened, but the client sees an outage. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerCommitTest {
    private final DatabaseClient database = SpannerContainer.freshDatabase();
    private final AtomicInteger answersToLose = new AtomicInteger();
    private final PaymentStores stores = PaymentStores.spanner(losingAnswers(), Clock.systemUTC());

    @Test
    void theRunnerSaysTheCommitIsUnclear() {
        answersToLose.set(1);
        assertThrows(CommitUnknownException.class, () -> stores.transactions().inTransaction(() -> { }));
    }

    @Test
    void aCommandWhoseAnswerIsLostIsNotAppliedTwice() {
        var commands = new Commands(new DomainRegistry().register(PaymentIntent.class, stores.intents()),
                stores.transactions(), stores.outbox(), stores.commandLog(), List.of());
        answersToLose.set(1);
        var now = Instant.now();

        var intent = commands.run(Command.named("Prepare", (caller, params, uow) -> uow.save(PaymentIntent.prepare(
                        Market.NG, "demo-caller", new Money(100, Market.NG.currency()),
                        new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG),
                        true, now, now.plusSeconds(60)))),
                null, new Caller(new Principal.ApiClient("demo-caller"), "demo-trace", null));

        assertEquals(1, count("payment_intents"));
        assertEquals(1, count("domain_events"));
        assertEquals(intent.id(), stores.intents().get(intent.id()).id());
    }

    private long count(String table) {
        try (var rows = database.singleUse().executeQuery(Statement.of("SELECT COUNT(*) FROM " + table))) {
            rows.next();
            return rows.getLong(0);
        }
    }

    private DatabaseClient losingAnswers() {
        return proxy(DatabaseClient.class, database, result ->
                result instanceof TransactionRunner runner ? proxy(TransactionRunner.class, runner, committed -> {
                    if (answersToLose.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                        throw SpannerExceptionFactory.newSpannerException(ErrorCode.UNAVAILABLE, "demo outage");
                    }
                    return committed;
                }) : result);
    }

    private static <T> T proxy(Class<T> type, T target, UnaryOperator<Object> afterwards) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, arguments) -> {
            try {
                return afterwards.apply(method.invoke(target, arguments));
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }));
    }
}
