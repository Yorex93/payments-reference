package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Requests that wait for a slow provider must not use up what the health check needs, or a slow provider restarts us. */
@SpringBootTest(classes = PaymentsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"payments.demo.run=false", "server.tomcat.threads.max=4", "server.tomcat.threads.min-spare=4"})
@Import(SlowProviderHttpTest.Waiting.class)
class SlowProviderHttpTest {
    private static final int WAITING = 50;
    private static final CountDownLatch ARRIVED = new CountDownLatch(WAITING);
    private static final CountDownLatch ANSWER = new CountDownLatch(1);

    @LocalServerPort
    private int port;

    @Test
    void manyWaitingRequestsDoNotStopOthers() throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var waiting = new ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (var i = 0; i < WAITING; i++) {
                waiting.add(http.sendAsync(request("/demo-waiting"), HttpResponse.BodyHandlers.ofString()));
            }
            try {
                assertEquals(200, http.send(request("/actuator/health/liveness"), HttpResponse.BodyHandlers.ofString()).statusCode());
                ARRIVED.await();
            } finally {
                ANSWER.countDown();
            }
            for (var answer : waiting) {
                assertEquals(200, answer.join().statusCode());
            }
        } catch (IOException tooLate) {
            throw new AssertionError("the health check found no free thread", tooLate);
        }
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10)).build();
    }

    @RestController
    static class Waiting {
        @GetMapping("/demo-waiting")
        String waiting() throws InterruptedException {
            ARRIVED.countDown();
            ANSWER.await();
            return "done";
        }
    }
}
