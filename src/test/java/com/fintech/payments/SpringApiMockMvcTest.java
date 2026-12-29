package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.roles.PaymentsComposition;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc coverage for the API role: prepare, confirm, customer feed, and merchant
 * accept. Controllers talk to use-case ports; the test only speaks HTTP.
 */
@SpringBootTest(
        classes = PaymentsApplication.class,
        properties = "payments.demo.run=false"
)
@AutoConfigureMockMvc
@ActiveProfiles("local")
class SpringApiMockMvcTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper objectMapper;

    @Autowired
    private PaymentsComposition platform;

    @Test
    void prepareConfirmAndCustomerFeed() throws Exception {
        var prepare = mockMvc.perform(post("/api/transfers/prepare")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "market": "NG",
                                  "callerId": "demo-caller",
                                  "amountMinor": 250000,
                                  "currency": "NGN",
                                  "destinationType": "NigerianBankAccount",
                                  "institutionId": "demo-ng-bank",
                                  "identifier": "0001112223",
                                  "channel": "API"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routeAvailable").value(true))
                .andReturn();
        var intentId = objectMapper.readTree(prepare.getResponse().getContentAsString()).get("intentId").asString();

        mockMvc.perform(post("/api/transfers/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "intentId": "%s",
                                  "callerId": "demo-caller",
                                  "idempotencyKey": "demo-http-ng-1",
                                  "sourceAccountId": "demo-source-ng",
                                  "market": "NG",
                                  "profile": "CUSTOMER"
                                }
                                """.formatted(intentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.state").value("COMPLETED"));

        mockMvc.perform(get("/api/customers/demo-source-ng/payments").param("pageSize", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void staffSeeAndReleaseACreditThatScreeningStopped() throws Exception {
        platform.screening().setInbound(ScreeningAdvice.CHALLENGE);
        try {
            mockMvc.perform(post("/callbacks/inbound")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "provider": "demo-ng-pos",
                                      "market": "NG",
                                      "method": "NG_POS_VIRTUAL_ACCOUNT",
                                      "providerRef": "demo-http-held-1",
                                      "amountMinor": 64000,
                                      "currency": "NGN",
                                      "destinationType": "NigerianBankAccount",
                                      "institutionId": "demo-ng-bank",
                                      "payerIdentifier": "0001112223",
                                      "destinationAccountRef": "demo-va-1"
                                    }
                                    """))
                    .andExpect(jsonPath("$.state").value("IN_REVIEW"));
        } finally {
            platform.screening().setInbound(ScreeningAdvice.ALLOW);
        }
        var listed = mockMvc.perform(get("/staff/credits/attention"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reason").value("IN_REVIEW"))
                .andExpect(jsonPath("$[0].overdue").value(false))
                .andReturn();
        var credit = objectMapper.readTree(listed.getResponse().getContentAsString()).get(0);
        var release = "/staff/credits/" + credit.get("creditId").asString() + "/release";

        mockMvc.perform(post(release).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": %d, \"reason\": \"nobody signed this\"}".formatted(credit.get("version").asLong())))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(release).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": %d, \"actor\": \"demo-officer\", \"reason\": \"false alarm\"}"
                                .formatted(credit.get("version").asLong())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.state").value("CREDITED"));
    }

    @Test
    void staffSeeTransfersThatWaitAndMustSayWhoTheyAre() throws Exception {
        mockMvc.perform(get("/staff/transfers/attention"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        mockMvc.perform(post("/staff/transfers/{transfer}/attempts/{attempt}/resolve", UUID.randomUUID(), UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"NO_ANSWER\", \"paid\": true, \"evidence\": \"demo-statement\"}"))
                .andExpect(status().isBadRequest());
    }

    /** Sending it again cannot help, so it must not be answered as if it could. */
    @Test
    void aRejectWithAnActorThatIsTooLongIsRefused() throws Exception {
        mockMvc.perform(post("/api/credits/{credit}/reject", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\": 1, \"actorOrReason\": \"DEMO\", \"actor\": \"" + "x".repeat(500) + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void merchantAcceptSettlesPosCredit() throws Exception {
        var inbound = mockMvc.perform(post("/callbacks/inbound")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "demo-ng-pos",
                                  "market": "NG",
                                  "method": "NG_POS_VIRTUAL_ACCOUNT",
                                  "providerRef": "demo-http-pos-1",
                                  "amountMinor": 64000,
                                  "currency": "NGN",
                                  "destinationType": "NigerianBankAccount",
                                  "institutionId": "demo-ng-bank",
                                  "payerIdentifier": "0001112223",
                                  "destinationAccountRef": "demo-terminal-1001"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("AWAITING_ACCEPTANCE"))
                .andReturn();
        JsonNode body = objectMapper.readTree(inbound.getResponse().getContentAsString());
        mockMvc.perform(post("/api/credits/" + body.get("creditId").asString() + "/accept")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedVersion": %d, "actorOrReason": "demo-merchant"}
                                """.formatted(body.get("version").asLong())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.state").value("CREDITED"));
    }
}
