package com.fintech.payments.load;

import com.fintech.payments.Fixtures;
import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.providers.eg.EgyptianSchemeReturnStrategy;
import com.fintech.payments.providers.spi.ReturnStrategy;
import com.fintech.payments.providers.za.SouthAfricanSchemeReturnStrategy;
import com.fintech.payments.roles.PaymentStores;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.shared.Market;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The whole service behind its own web server, asked over HTTP: a quote and its confirmation for each
 * payment. Meanwhile somebody asks for the health check, as an orchestrator that restarts instances does.
 */
final class HttpLoad {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private HttpLoad() {
    }

    static void run(int[] rates, int seconds) {
        try (var service = new SpringApplicationBuilder(PaymentsApplication.class, SlowProvider.class).run(
                "--server.port=0", "--payments.demo.adapters=true", "--payments.demo.run=false", "--spring.main.banner-mode=off", "--logging.level.root=ERROR");
             var http = HttpClient.newHttpClient()) {
            var client = new Client(http, "http://localhost:" + service.getEnvironment().getProperty("local.server.port"));
            System.out.printf("%8s %8s %8s %8s %10s %9s %8s %18s%n",
                    "target/s", "p50 ms", "p95 ms", "p99 ms", "completed", "not paid", "errors", "slowest health ms");
            Load.atRate(20, Duration.ofSeconds(3), index -> client.pay("warm-" + index)); // not reported
            for (var rate : rates) {
                step(client, rate, seconds);
            }
        }
    }

    private static void step(Client client, int rate, int seconds) {
        var states = new ConcurrentHashMap<String, AtomicLong>();
        var slowest = new AtomicLong();
        var running = new AtomicBoolean(true);
        var health = Thread.ofVirtual().start(() -> {
            while (running.get()) {
                var from = System.nanoTime();
                client.get("/actuator/health/liveness");
                slowest.accumulateAndGet((System.nanoTime() - from) / 1_000_000, Math::max);
                Delays.sleep(Duration.ofMillis(100));
            }
        });
        var result = Load.atRate(rate, Duration.ofSeconds(seconds), index ->
                states.computeIfAbsent(client.pay("http-" + rate + "-" + index), ignored -> new AtomicLong()).incrementAndGet());
        running.set(false);
        LoadTest.join(health);
        var completed = states.getOrDefault("COMPLETED", new AtomicLong()).get();
        System.out.printf("%8d %8d %8d %8d %10d %9d %8d %18d%n", rate, result.p50(), result.p95(), result.p99(),
                completed, result.requests() - completed, result.errors(), slowest.get());
        if (completed < result.requests()) {
            System.out.println("         " + states + (result.firstError() == null ? "" : ", first error: " + result.firstError()));
        }
    }

    private record Client(HttpClient http, String address) {
        /** @return the state the payment was in when the answer came */
        String pay(String key) {
            var quote = post("/api/transfers/prepare", """
                    {"market": "NG", "callerId": "load", "amountMinor": 1000, "currency": "NGN", "channel": "API",
                     "destinationType": "NigerianBankAccount", "institutionId": "demo-ng-bank", "identifier": "0001112223"}""");
            var intent = JSON.readTree(quote).path("intentId").asString();
            return JSON.readTree(post("/api/transfers/confirm", """
                    {"intentId": "%s", "callerId": "load", "idempotencyKey": "%s", "sourceAccountId": "%s", "market": "NG"}"""
                    .formatted(intent, key, key))).path("state").asString();
        }

        String get(String path) {
            return send(HttpRequest.newBuilder(URI.create(address + path)).GET());
        }

        private String post(String path, String body) {
            return send(HttpRequest.newBuilder(URI.create(address + path)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)));
        }

        private String send(HttpRequest.Builder request) {
            try {
                var response = http.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("answered " + response.statusCode());
                }
                return response.body();
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
    }

    @Configuration
    static class SlowProvider {
        /** The in-memory stores look at every payment ever made for each request, which no database does. */
        @Bean
        PaymentStores stores() {
            return LoadTest.newStores();
        }

        @Bean
        LoadTest.Provider provider() {
            return new LoadTest.Provider();
        }

        @Bean
        ReturnStrategy egypt() {
            return new EgyptianSchemeReturnStrategy();
        }

        @Bean
        ReturnStrategy southAfrica() {
            return new SouthAfricanSchemeReturnStrategy();
        }

        @Bean
        RoutingPolicy policy(LoadTest.Provider provider) {
            return Fixtures.priority(Market.NG, true, Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10));
        }
    }
}
