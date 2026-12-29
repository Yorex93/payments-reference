package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Somebody books a posting in the ledger by hand. If it is not the one the payment needs, the ledger check has to say so. */
@Testcontainers(disabledWithoutDocker = true)
class HandPostingTest {
    private static final Money AMOUNT = new Money(75_000, Market.NG.currency());
    private static final String LEDGER = "by-hand";
    private static FormanceCoreBanking ledger;

    private final TestClock clock = new TestClock();
    private final String customer = "customer-" + UUID.randomUUID();
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder().ledger(ledger).deliverInBackground().clock(clock).provider(nip)
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .build();

    @BeforeAll
    static void connect() {
        ledger = new FormanceCoreBanking(FormanceContainer.url(), LEDGER, Duration.ofSeconds(10));
        ledger.createLedger();
    }

    /** The key and the amount are right, and the customer pays a second time while the hold stays. */
    @Test
    void aPostingFromAnotherAccountIsADifference() throws Exception {
        var paid = paidButNotBooked();
        book(entry(LedgerKeys.post(paid.id()), "customers:" + customer, "clearing:NGN", "NGN/2"));

        assertTrue(difference().contains("another account"), difference());
    }

    @Test
    void aPostingToAnotherAccountIsADifference() throws Exception {
        var paid = paidButNotBooked();
        book(entry(LedgerKeys.post(paid.id()), hold(paid), "customers:somebody", "NGN/2"));

        assertTrue(difference().contains("another account"), difference());
    }

    @Test
    void aPostingInAnotherUnitIsNamedAsOne() throws Exception {
        var paid = paidButNotBooked();
        book("{\"reference\":\"" + LedgerKeys.post(paid.id()) + "\",\"force\":true,\"postings\":[{\"source\":\"" + hold(paid)
                + "\",\"destination\":\"clearing:NGN\",\"amount\":75000,\"asset\":\"NGN\"}]}");

        assertTrue(difference().contains("unit"), difference());
    }

    /** The ledger keeps the key of a posting that was undone, so only this check can tell. */
    @Test
    void aPostingThatWasUndoneIsADifference() throws Exception {
        var paid = paidButNotBooked();
        platform.workers().relayOutbox();
        var number = ledger.find(LedgerKeys.post(paid.id())).orElseThrow().reference().replace("formance-", "");
        send("/transactions/" + number + "/revert?force=true", "");

        assertTrue(difference().contains("undone"), difference());
    }

    /** What staff are shown is what the service would have sent, so booking it settles the payment. */
    @Test
    void whatStaffAreShownIsWhatThePaymentNeeds() throws Exception {
        var paid = paidButNotBooked();
        var posting = LedgerPosting.captureHold(LedgerKeys.post(paid.id()), paid.id(), AMOUNT, null);
        book(JsonMapper.shared().writeValueAsString(ledger.request(posting)));

        assertEquals("no difference", difference());
        assertEquals(75_000, ledger.balance(customer, AMOUNT.currency()));
        platform.workers().relayOutbox();
        assertEquals(0, platform.workers().backlog().messages(), "the service takes it for its own");
        assertEquals(75_000, ledger.balance(customer, AMOUNT.currency()));
    }

    private Transfer paidButNotBooked() {
        var credit = UUID.randomUUID();
        ledger.postInboundCredit(LedgerKeys.credit(credit), credit, new Money(150_000, Market.NG.currency()), customer);
        nip.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller", new IdempotencyKey("demo-key"),
                TransferProfile.CUSTOMER, customer, Market.NG));
    }

    private String difference() {
        compare();
        return platform.ledgerDifferences().open(10).stream().map(LedgerDifferences.Difference::what).findFirst().orElse("no difference");
    }

    private long compare() {
        clock.advance(Duration.ofMinutes(20));
        return platform.scheduler().compareWithLedger();
    }

    private static String hold(Transfer transfer) {
        return "transfers:" + transfer.id() + ":hold";
    }

    private static String entry(String key, String source, String destination, String asset) {
        return "{\"reference\":\"" + key + "\",\"postings\":[{\"source\":\"" + source + "\",\"destination\":\"" + destination
                + "\",\"amount\":75000,\"asset\":\"" + asset + "\"}]}";
    }

    private static void book(String transaction) throws IOException, InterruptedException {
        send("/transactions", transaction);
    }

    private static void send(String path, String body) throws IOException, InterruptedException {
        try (var http = HttpClient.newHttpClient()) {
            var answer = http.send(HttpRequest.newBuilder(URI.create(FormanceContainer.url() + "/v2/" + LEDGER + path))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(List.of(200, 201).contains(answer.statusCode()), answer.body());
        }
    }
}
