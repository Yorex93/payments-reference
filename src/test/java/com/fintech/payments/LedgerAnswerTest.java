package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The limit covers the whole answer. A ledger that stops in the middle of one would hold a delivery for ever. */
class LedgerAnswerTest {
    @Test
    void anAnswerThatNeverEndsIsGivenUp() throws IOException {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> beginAnAnswer(server));
            var ledger = new FormanceCoreBanking(URI.create("http://127.0.0.1:" + server.getLocalPort()), "demo", Duration.ofMillis(300));

            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(IllegalStateException.class, () -> ledger.find("demo-key")));
        }
    }

    private static void beginAnAnswer(ServerSocket server) {
        try {
            while (true) {
                var client = server.accept(); // left open: the rest never comes
                client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 500\r\n\r\n{".getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().flush();
            }
        } catch (IOException closed) {
            // the test is over
        }
    }
}
