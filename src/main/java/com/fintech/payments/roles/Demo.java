package com.fintech.payments.roles;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.runtime.CorrelationContext;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * {@code ./gradlew run} entrypoint. Sends one customer payment in each market through
 * the shared composition root so the four address types and the four roles are exercised
 * together. Outcomes are printed; nothing here is a second implementation of the rules.
 *
 * <p>The demo also prepares the four quotes on virtual threads, pages the customer feed
 * with a keyset cursor, and confirms one payment under a short user wait so a slow
 * provider would return {@code PROCESSING} without cancelling the socket.
 */
public final class Demo {
    private Demo() {
    }

    public static void main(String[] args) {
        CorrelationContext.run("demo-correlation", () -> {
            var platform = DemoPlatform.create();
            var api = platform.api();
            var commands = List.of(
                    prepare(Market.NG, new Money(250_000, Market.NG.currency()),
                            new Destination.NigerianBankAccount(new InstitutionId("demo-ng-bank"), "0001112223")),
                    prepare(Market.KE, new Money(15_000, Market.KE.currency()),
                            new Destination.KenyanMpesaWallet(new InstitutionId("demo-ke-wallet"), "254700000001")),
                    prepare(Market.EG, new Money(50_000, Market.EG.currency()),
                            new Destination.EgyptianIpa(new InstitutionId("demo-eg-bank"), "demo.user@instapay.example")),
                    prepare(Market.ZA, new Money(80_000, Market.ZA.currency()),
                            new Destination.SouthAfricanShapId(new InstitutionId("demo-za-bank"), "demo-1001@bank"))
            );
            var intents = commands.stream().map(api::prepare).toList();
            send(api, intents.get(0), Market.NG, "demo-ng-1", null);
            send(api, intents.get(1), Market.KE, "demo-ke-1", Duration.ofSeconds(2));
            send(api, intents.get(2), Market.EG, "demo-eg-1", null);
            send(api, intents.get(3), Market.ZA, "demo-za-1", null);

            var internalIntent = api.prepare(prepare(
                    Market.NG,
                    new Money(10_000, Market.NG.currency()),
                    new Destination.NigerianBankAccount(new InstitutionId("demo-ng-bank"), "0001112299")
            ));
            var book = api.confirm(new ConfirmCommand(
                    internalIntent.id(),
                    "demo-caller",
                    new IdempotencyKey("demo-internal-1"),
                    TransferProfile.INTERNAL,
                    "demo-source-ng",
                    Market.NG
            ));
            System.out.println("INTERNAL book transfer -> " + book.state()
                    + " legs=" + platform.customerPayments().all().stream()
                    .filter(row -> row.paymentId().equals(book.id()))
                    .map(row -> row.leg().name())
                    .sorted()
                    .toList());

            var feed = platform.customerPaymentQuery().page("demo-source-ng", null, 10);
            System.out.println("customer feed demo-source-ng size=" + feed.items().size()
                    + " hasMore=" + feed.hasMore()
                    + " statuses=" + feed.items().stream().map(row -> row.status().name()).toList());
            var leakedUnknown = feed.items().stream().anyMatch(row -> row.status().name().equals("UNKNOWN"));
            if (leakedUnknown) {
                throw new IllegalStateException("customer feed leaked UNKNOWN");
            }
            var repair = platform.scheduler().repairCustomerPayments(Instant.EPOCH);
            System.out.println("drift repair"
                    + " missing=" + repair.missing()
                    + " behind=" + repair.behind());
            System.out.println("correlation=" + CorrelationContext.current()
                    + " customer PROCESSING mapped from UNKNOWN/SUBMITTED="
                    + CustomerPaymentStatus.PROCESSING);
            System.out.println("roles wired: payments-api, payments-callbacks, payments-workers, payments-scheduler");
            System.out.println("pending outbox after relay: " + platform.workers().backlog().messages());
        });
    }

    private static PrepareCommand prepare(Market market, Money amount, Destination destination) {
        return new PrepareCommand(
                market,
                "demo-caller",
                amount,
                destination,
                "API",
                new ConfigStamp("git:demo", "bundle:demo-1", market, "demo-rule", "DEFAULT", 1)
        );
    }

    private static void send(
            PaymentsApi api,
            PaymentIntent intent,
            Market market,
            String key,
            Duration userWaitBudget
    ) {
        var command = new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey(key),
                TransferProfile.CUSTOMER,
                "demo-source-" + market.name().toLowerCase(Locale.ROOT),
                market
        );
        var transfer = userWaitBudget == null ? api.confirm(command) : api.confirm(command, userWaitBudget);
        if (userWaitBudget != null && transfer.state().name().equals("SUBMITTED")) {
            transfer = api.awaitDetached(transfer.id());
        }
        System.out.println(market + " " + intent.destination().getClass().getSimpleName()
                + " -> " + transfer.state()
                + " profile=" + transfer.profile()
                + " attempts=" + transfer.attempts().size());
    }
}
