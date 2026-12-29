package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.port.InitiateTransferUseCase;
import com.fintech.payments.outbound.app.port.PrepareTransferUseCase;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;
import com.google.cloud.spanner.DatabaseClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The Spring application switched to real infrastructure by configuration alone. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = PaymentsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"payments.demo.run=false", "payments.demo.adapters=true"})
class RealInfrastructureBootTest {
    private static DatabaseClient database;

    @Autowired
    private PrepareTransferUseCase prepare;
    @Autowired
    private InitiateTransferUseCase initiate;
    @Autowired
    private FormanceCoreBanking ledger;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        database = SpannerContainer.freshDatabase();
        properties.add("payments.spanner.database", SpannerContainer::latestDatabase);
        properties.add("payments.spanner.emulator-host", SpannerContainer::emulatorHost);
        properties.add("payments.formance.url", FormanceContainer::url);
        properties.add("payments.formance.ledger", () -> "boot");
    }

    @Test
    void aFundedPaymentCompletesAndTheWorkerPostsItToTheLedger() {
        var account = "funded-" + UUID.randomUUID();
        var creditId = UUID.randomUUID();
        ledger.postInboundCredit(LedgerKeys.credit(creditId), creditId, new Money(800, Market.NG.currency()), account);

        var transfer = pay(account, "boot-funded");

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals(TransferState.COMPLETED, stored(transfer).state());
        // Nothing here calls the relay: the application's own scheduled worker has to deliver the capture.
        await("the worker to capture the hold")
                .atMost(Duration.ofSeconds(20))
                .until(() -> ledger.find(LedgerKeys.post(transfer.id())).isPresent());
        assertEquals(300, ledger.balance(account, Market.NG.currency()));
    }

    @Test
    void aPaymentFromAnEmptyAccountIsRefusedByTheRealLedgerAndStoredInSpanner() {
        var transfer = pay("nobody", "boot-empty");

        assertEquals("INSUFFICIENT_FUNDS", transfer.failureReason());
        assertEquals(TransferState.REJECTED, stored(transfer).state());
    }

    @Test
    void demoProvidersBesideARealDatabaseHaveToBeAskedFor() {
        var application = new SpringApplicationBuilder(PaymentsApplication.class).web(WebApplicationType.NONE).profiles("workers");

        var refused = assertThrows(BeanCreationException.class, () -> application.run(
                "--payments.spanner.database=" + SpannerContainer.latestDatabase(),
                "--payments.spanner.emulator-host=" + SpannerContainer.emulatorHost()).close());
        assertTrue(refused.getMessage().contains("payments.demo.adapters"), refused::getMessage);
    }

    private Transfer pay(String account, String key) {
        var intent = prepare.prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(500, Market.NG.currency()),
                new Destination.NigerianBankAccount(new InstitutionId("demo-ng-bank"), "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return initiate.initiate(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey(key),
                TransferProfile.CUSTOMER, account, Market.NG));
    }

    private static Transfer stored(Transfer transfer) {
        return PaymentStores.spanner(database, Clock.systemUTC()).transfers().get(transfer.id());
    }
}
