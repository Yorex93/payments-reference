package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.roles.PaymentsComposition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What callers are told when a request is wrong, and what operators can see and do. */
// The name keeps this context apart from the other web tests, which use the same scripted providers.
@SpringBootTest(classes = PaymentsApplication.class, properties = {"payments.demo.run=false", "spring.application.name=web-edge"})
@AutoConfigureMockMvc
@ActiveProfiles("local")
class WebEdgeTest {
    @Autowired
    private MockMvc web;
    @Autowired
    private JsonMapper json;
    @Autowired
    private LedgerDifferences differences;
    @Autowired
    private PaymentsComposition platform;

    @ParameterizedTest
    @CsvSource({"XX,NGN,market", "NG,XXX,currency", "NG,KES,currency"})
    void aQuoteThatMakesNoSenseIsTheCallersMistake(String market, String currency, String named) throws Exception {
        quote(market, currency, "demo-caller").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString(named)))
                .andExpect(content().string(not(containsString("com.fintech"))));
    }

    /** Rounding or guessing an amount would be deciding what somebody pays. */
    @ParameterizedTest
    @ValueSource(strings = {"1000.9", "1e3", "\"1000\"", "true", "null", "-5", "0", "99999999999999999999"})
    void anAmountIsAWholeNumberOrRefused(String amount) throws Exception {
        send("/api/transfers/prepare", """
                {"market": "NG", "callerId": "demo", "amountMinor": %s, "currency": "NGN", "destinationType": "NigerianBankAccount",
                 "institutionId": "demo-ng-bank", "identifier": "0001112223"}
                """.formatted(amount)).andExpect(status().isBadRequest());
    }

    @Test
    void textThatDoesNotFitIsRefused() throws Exception {
        quote("NG", "NGN", "x".repeat(129)).andExpect(status().isBadRequest());
    }

    @Test
    void anIdThatIsNotOneIsRefused() throws Exception {
        confirm("not-an-id", "demo-edge-id", "demo-source").andExpect(status().isBadRequest());
        send("/api/credits/not-an-id/accept", "{\"expectedVersion\": 1, \"actorOrReason\": \"demo\"}").andExpect(status().isBadRequest());
    }

    @Test
    void whatDoesNotExistIsNotFound() throws Exception {
        confirm(UUID.randomUUID().toString(), "demo-edge-none", "demo-source").andExpect(status().isNotFound());
        send("/api/credits/" + UUID.randomUUID() + "/accept", "{\"expectedVersion\": 1, \"actorOrReason\": \"demo\"}")
                .andExpect(status().isNotFound());
        send("/callbacks/outbound", "{\"providerCode\": \"demo-ng-nip\", \"providerReference\": \"demo-none\", \"outcome\": \"UNKNOWN\", \"reason\": \"X\"}")
                .andExpect(status().isNotFound());
    }

    @Test
    void aKeyThatPaidForSomethingElseIsAConflict() throws Exception {
        confirm(quoteId(), "demo-edge-reused", "demo-source").andExpect(status().isOk());
        confirm(quoteId(), "demo-edge-reused", "demo-other-source").andExpect(status().isConflict());
    }

    @Test
    void aQuoteIsUsedOnce() throws Exception {
        var quote = quoteId();
        confirm(quote, "demo-edge-first", "demo-source").andExpect(status().isOk());
        confirm(quote, "demo-edge-second", "demo-source").andExpect(status().isConflict());
    }

    @Test
    void nobodyCanAskForAnEndlessPage() throws Exception {
        web.perform(get("/api/customers/demo-source/payments").param("pageSize", "100")).andExpect(status().isOk());
        web.perform(get("/api/customers/demo-source/payments").param("pageSize", "101")).andExpect(status().isBadRequest());
        web.perform(get("/api/customers/demo-source/payments").param("cursor", "nonsense")).andExpect(status().isBadRequest());
    }

    @Test
    void aRequestKeepsItsCorrelationIdAndABadOneIsReplaced() throws Exception {
        web.perform(get("/api/customers/demo/payments").header("X-Correlation-Id", "demo-trace-1"))
                .andExpect(header().string("X-Correlation-Id", "demo-trace-1"));
        web.perform(get("/api/customers/demo/payments").header("X-Correlation-Id", "two\tlines"))
                .andExpect(header().string("X-Correlation-Id", not(containsString("lines"))));
    }

    /** The provider will not send it again, and it may be about money. */
    @Test
    void aRefusedCallbackWaitsForStaffUntilItIsHandled() throws Exception {
        send("/callbacks/inbound", "{\"account\": \"0001112223\", \"note\": \"demo-unreadable\"}").andExpect(status().isBadRequest());

        var listed = web.perform(get("/staff/messages/refused")).andExpect(status().isOk())
                .andExpect(content().string(containsString("***2223"))).andExpect(content().string(not(containsString("0001112223"))))
                .andReturn().getResponse().getContentAsString();
        var id = "";
        for (var message : json.readTree(listed)) {
            if (message.path("body").asString().contains("demo-unreadable")) {
                id = message.path("id").asString();
                assertEquals(400, message.path("status").asInt());
            }
        }
        send("/staff/messages/" + id + "/handled", "{\"note\": \"nobody signed this\"}").andExpect(status().isBadRequest());
        var handled = "{\"actor\": \"demo-officer\", \"note\": \"asked the provider\"}";
        send("/staff/messages/" + id + "/handled", handled).andExpect(status().isNoContent());
        send("/staff/messages/" + id + "/handled", handled).andExpect(status().isNotFound());
        web.perform(get("/staff/messages/refused")).andExpect(content().string(not(containsString("demo-unreadable"))));
    }

    /** An address such as name@bank says who somebody is, as an account number does. */
    @Test
    void anAddressInARefusedCallbackIsMasked() throws Exception {
        send("/callbacks/inbound", "{\"payerIdentifier\": \"demo.user@instapay.example\", \"note\": \"demo-masked\"}").andExpect(status().isBadRequest());

        web.perform(get("/staff/messages/refused")).andExpect(content().string(containsString("demo-masked")))
                .andExpect(content().string(containsString("***@instapay.example")))
                .andExpect(content().string(not(containsString("demo.user"))));
    }

    /** It may be a payment that somebody sent by hand, so it must not be answered with a 200 and forgotten. */
    @Test
    void aCallbackFromAProviderThatWasNeverUsedWaitsForStaff() throws Exception {
        confirm(quoteId(), "demo-edge-stranger", "demo-source").andExpect(status().isOk());
        var paid = platform.transfers().all().stream()
                .filter(transfer -> transfer.idempotencyKey().value().equals("demo-edge-stranger")).findFirst().orElseThrow();
        var callback = "{\"providerCode\": \"demo-stranger\", \"providerReference\": \"%s\", \"outcome\": \"SUCCEEDED\", \"providerRef\": \"demo\"}";

        send("/callbacks/outbound", callback.formatted(paid.providerReference())).andExpect(status().isNotFound());

        web.perform(get("/staff/messages/refused")).andExpect(content().string(containsString("demo-stranger")));
    }

    @Test
    void aCallbackThatIsFarTooLongIsNotRead() throws Exception {
        send("/callbacks/inbound", "\"demo-endless" + "x".repeat(70_000) + "\"").andExpect(status().is(413));

        web.perform(get("/staff/messages/refused")).andExpect(content().string(containsString("demo-endless")));
    }

    /** The server decodes a path before it chooses who answers, so the log must not look at the raw one. */
    @Test
    void aCallbackIsKeptHoweverItsPathIsWritten() throws Exception {
        web.perform(post(URI.create("/%63allbacks/inbound")).contentType(MediaType.APPLICATION_JSON).content("{\"note\": \"demo-encoded\"}"))
                .andExpect(status().isBadRequest());

        web.perform(get("/staff/messages/refused")).andExpect(content().string(containsString("demo-encoded")));
    }

    @Test
    void anOrdinaryRequestHasALimitToo() throws Exception {
        send("/api/transfers/prepare", "\"" + "x".repeat(70_000) + "\"").andExpect(status().is(413));
    }

    @Test
    void staffExplainADifferenceWithTheLedger() throws Exception {
        var payment = UUID.randomUUID();
        differences.found(payment, LedgerDifferences.Kind.TRANSFER, "the ledger lacks demo-key");
        web.perform(get("/staff/ledger/differences")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].paymentId").value(payment.toString()))
                .andExpect(content().string(containsString("the ledger lacks demo-key")));
        var path = "/staff/ledger/differences/" + payment + "/settle";

        send(path, "{\"what\": \"the ledger lacks demo-key\", \"note\": \"nobody signed this\"}").andExpect(status().isBadRequest());
        send(path, "{\"actor\": \"demo-officer\", \"note\": \"posted by hand\"}").andExpect(status().isBadRequest());
        send(path, "{\"what\": \"a fee\", \"actor\": \"demo-officer\", \"note\": \"read long ago\"}").andExpect(status().isConflict());
        send(path, "{\"what\": \"the ledger lacks demo-key\", \"actor\": \"demo-officer\", \"note\": \"posted by hand\"}").andExpect(status().isNoContent());

        send(path, "{\"what\": \"the ledger lacks demo-key\", \"actor\": \"demo-officer\", \"note\": \"again\"}").andExpect(status().isNotFound());
        web.perform(get("/staff/ledger/differences")).andExpect(content().json("[]"));
    }

    @Test
    void staffSetAsideAPostingThatCannotBeDelivered() throws Exception {
        var path = "/staff/postings/" + UUID.randomUUID() + "/set-aside";
        web.perform(get("/staff/postings/failing")).andExpect(status().isOk()).andExpect(content().json("[]"));

        send(path, "{\"note\": \"nobody signed this\"}").andExpect(status().isBadRequest());
        send(path, "{\"actor\": \"demo-officer\", \"note\": \"posted by hand\"}").andExpect(status().isNotFound());
    }

    @Test
    void staffStopAndStartAProvider() throws Exception {
        for (var action : new String[]{"stop", "start"}) {
            send("/staff/providers/demo-ng-nip-a/" + action, "{\"reason\": \"nobody signed this\"}").andExpect(status().isBadRequest());
        }
        var signed = "{\"actor\": \"demo-officer\", \"reason\": \"DEMO\"}";
        send("/staff/providers/demo-misspelt/stop", signed).andExpect(status().isNotFound());

        send("/staff/providers/demo-ng-nip-a/stop", signed).andExpect(status().isOk());
        try {
            web.perform(get("/staff/providers/stopped")).andExpect(jsonPath("$").value(hasItem("demo-ng-nip-a")));
        } finally {
            send("/staff/providers/demo-ng-nip-a/start", signed).andExpect(status().isOk());
        }
        web.perform(get("/staff/providers/stopped")).andExpect(jsonPath("$").value(not(hasItem("demo-ng-nip-a"))));
    }

    @Test
    void operatorsCanWatchIt() throws Exception {
        web.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        web.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        web.perform(get("/actuator/prometheus")).andExpect(status().isOk())
                .andExpect(content().string(containsString("payments_outbox_messages")));
    }

    /** Prometheus writes names its own way, and an alert on a series that nobody sends never fires. */
    @Test
    void everySeriesInTheAlertRulesIsServed() throws Exception {
        confirm(quoteId(), "demo-edge-metrics", "demo-source").andExpect(status().isOk());
        var served = web.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();

        var used = Pattern.compile("\\bpayments_[a-z_]+").matcher(Files.readString(Path.of("ops/alerts.yml"))).results()
                .map(MatchResult::group).collect(Collectors.toCollection(TreeSet::new));

        assertTrue(used.size() > 5, used::toString);
        for (var series : used) {
            assertTrue(Pattern.compile("(?m)^" + series + "[ {]").matcher(served).find(), series + " is in an alert and not served");
        }
    }

    @ParameterizedTest
    @CsvSource({"NG,NGN,NigerianBankAccount,0001112223,", "KE,KES,KenyanMpesaWallet,254700000001,", "KE,KES,KenyanPaybill,123456,demo-ref",
            "KE,KES,KenyanTill,123456,", "EG,EGP,EgyptianIban,EG380019000500000000263180002,", "EG,EGP,EgyptianIpa,demo@instapay.example,",
            "ZA,ZAR,SouthAfricanShapId,demo@bank,", "ZA,ZAR,SouthAfricanBankAccount,1234567890,250655"})
    void everyKindOfAddressCanBePaid(String market, String currency, String type, String identifier, String detail) throws Exception {
        prepareTo(market, currency, type, identifier, detail).andExpect(status().isOk());
    }

    /** The money would leave the customer's account and wait for a provider to refuse it. */
    @ParameterizedTest
    @CsvSource({"NG,NGN,NigerianBankAccount,000111222,", "NG,NGN,NigerianBankAccount,000111222x,", "KE,KES,KenyanMpesaWallet,0700000001,",
            "KE,KES,KenyanPaybill,12,demo-ref", "KE,KES,KenyanTill,<b>,", "EG,EGP,EgyptianIban,EG380019000500000000263180003,",
            "EG,EGP,EgyptianIpa,a b@bank,", "ZA,ZAR,SouthAfricanShapId,demo,", "ZA,ZAR,SouthAfricanBankAccount,1234567890,25"})
    void anAddressThatCannotExistIsRefused(String market, String currency, String type, String identifier, String detail) throws Exception {
        prepareTo(market, currency, type, identifier, detail).andExpect(status().isBadRequest());
    }

    private ResultActions prepareTo(String market, String currency, String type, String identifier, String detail) throws Exception {
        return send("/api/transfers/prepare", """
                {"market": "%s", "callerId": "demo", "amountMinor": 1000, "currency": "%s", "destinationType": "%s",
                 "institutionId": "demo", "identifier": "%s"%s}
                """.formatted(market, currency, type, identifier, detail == null ? "" : ", \"identifierDetail\": \"" + detail + "\""));
    }

    @Test
    void onlyTheServiceItselfMovesTreasuryMoney() throws Exception {
        send("/api/transfers/confirm", """
                {"intentId": "%s", "callerId": "demo-caller", "idempotencyKey": "demo-edge-treasury", "sourceAccountId": "demo",
                 "market": "NG", "profile": "TREASURY"}
                """.formatted(quoteId())).andExpect(status().isBadRequest());
    }

    private String quoteId() throws Exception {
        var answer = quote("NG", "NGN", "demo-caller").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(answer).get("intentId").asString();
    }

    private ResultActions quote(String market, String currency, String caller) throws Exception {
        return send("/api/transfers/prepare", """
                {"market": "%s", "callerId": "%s", "amountMinor": 1000, "currency": "%s", "channel": "API",
                 "destinationType": "NigerianBankAccount", "institutionId": "demo-ng-bank", "identifier": "0001112223"}
                """.formatted(market, caller, currency));
    }

    private ResultActions confirm(String quote, String key, String source) throws Exception {
        return send("/api/transfers/confirm", """
                {"intentId": "%s", "callerId": "demo-caller", "idempotencyKey": "%s", "sourceAccountId": "%s", "market": "NG"}
                """.formatted(quote, key, source));
    }

    /** A 4xx says that nothing was done. A client that then pays with a new key pays twice. */
    @Test
    void aClientThatWantsAnotherFormatIsNotToldThatItsPaymentFailed() throws Exception {
        web.perform(post("/api/transfers/confirm").accept(MediaType.TEXT_XML).contentType(MediaType.APPLICATION_JSON).content("""
                        {"intentId": "%s", "callerId": "demo-caller", "idempotencyKey": "demo-edge-xml", "sourceAccountId": "demo-source",
                         "market": "NG", "profile": "CUSTOMER"}
                        """.formatted(quoteId())))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    private ResultActions send(String path, String body) throws Exception {
        return web.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
