package com.fintech.payments.adapter.spanner;

import com.fintech.payments.SpannerContainer;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.Key;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** A database that goes silent must fail requests, not hold them: each one waiting holds a thread and a customer. */
@Testcontainers(disabledWithoutDocker = true)
class SpannerOutageTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final Duration PATIENCE = Duration.ofSeconds(6);

    private Proxy proxy;
    private Spanner spanner;
    private DatabaseClient database;

    @BeforeEach
    void connectThroughAProxy() throws IOException {
        SpannerContainer.freshDatabase();
        var emulator = SpannerContainer.emulatorHost().split(":");
        proxy = new Proxy(emulator[0], Integer.parseInt(emulator[1]));
        var id = DatabaseId.of(SpannerContainer.latestDatabase());
        spanner = SpannerConnection.open(id, "localhost:" + proxy.port(), TIMEOUT);
        database = spanner.getDatabaseClient(id);
        assertDoesNotThrow(this::query);
    }

    @AfterEach
    void close() throws IOException {
        proxy.close();
        spanner.close();
    }

    @Test
    void aSilentDatabaseFailsEveryKindOfCall() {
        proxy.silent = true;

        fails(this::query);
        fails(() -> database.singleUse().readRow("transfers", Key.of("none"), List.of("state")));
        fails(() -> new SpannerProviderSwitches(database).record("demo", true, "demo", "DEMO"));
        fails(() -> database.readWriteTransaction().run(transaction -> {
            transaction.buffer(Mutation.delete("transfers", Key.of(UUID.randomUUID().toString())));
            return null;
        }));
    }

    @Test
    void anAbsentDatabaseFailsAndItsReturnIsNoticed() throws IOException {
        proxy.refuse();
        fails(this::query);

        proxy.accept();
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (true) {
                try {
                    query();
                    return;
                } catch (SpannerException stillAway) {
                    Thread.sleep(200);
                }
            }
        });
    }

    /** The recovery jobs work while they read, which takes far longer than one answer may. */
    @Test
    void aLongScanIsNotCutOff() throws InterruptedException {
        var rows = 0;
        try (var scan = database.singleUse().executeQuery(Statement.of(
                "SELECT REPEAT('x', 200000) FROM UNNEST(GENERATE_ARRAY(1, 300))"))) {
            while (scan.next()) {
                rows++;
                Thread.sleep(10);
            }
        }
        assertEquals(300, rows);
    }

    /** Here the database itself needs longer than the limit, but never leaves us waiting for the next piece. */
    @Test
    void aScanThatArrivesSlowlyIsNotCutOff() {
        proxy.slow = true;
        var rows = 0;
        try (var scan = database.singleUse().executeQuery(Statement.of(
                "SELECT REPEAT('x', 1000) FROM UNNEST(GENERATE_ARRAY(1, 6000))"))) {
            while (scan.next()) {
                rows++;
            }
        }
        assertEquals(6_000, rows);
    }

    @Test
    void aScanThatStopsHalfwayFails() {
        proxy.slow = true;
        proxy.silentAfter = 1_000_000;

        fails(() -> {
            try (var scan = database.singleUse().executeQuery(Statement.of(
                    "SELECT REPEAT('x', 1000) FROM UNNEST(GENERATE_ARRAY(1, 3000))"))) {
                while (scan.next()) {
                    // only the end matters
                }
            }
        });
    }

    private static void fails(Runnable call) {
        assertTimeoutPreemptively(PATIENCE, () -> assertThrows(SpannerException.class, call::run));
    }

    private void query() {
        try (var row = database.singleUse().executeQuery(Statement.of("SELECT 1"))) {
            row.next();
        }
    }

    /** Passes bytes on until told to swallow them. */
    private static final class Proxy {
        private final String host;
        private final int target;
        private final List<Socket> open = new CopyOnWriteArrayList<>();
        private volatile ServerSocket server;
        private volatile boolean silent;
        private volatile boolean slow;
        private volatile long silentAfter = Long.MAX_VALUE;

        private Proxy(String host, int target) throws IOException {
            this.host = host;
            this.target = target;
            listen(0);
        }

        private int port() {
            return server.getLocalPort();
        }

        private void listen(int port) throws IOException {
            var listening = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
            server = listening;
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        var near = listening.accept();
                        var far = new Socket(host, target);
                        open.addAll(List.of(near, far));
                        pipe(near, far);
                        pipe(far, near);
                    }
                } catch (IOException closed) {
                    // the test is over, or the database is away
                }
            });
        }

        private void pipe(Socket from, Socket to) {
            Thread.ofVirtual().start(() -> {
                var buffer = new byte[8192];
                var passed = 0L;
                try {
                    for (int read; (read = from.getInputStream().read(buffer)) >= 0; ) {
                        passed += read;
                        if (!silent && passed < silentAfter) {
                            to.getOutputStream().write(buffer, 0, read);
                        }
                        if (slow) {
                            Thread.sleep(3); // about half a second for each piece of a megabyte
                        }
                    }
                } catch (IOException | InterruptedException closed) {
                    // as above
                }
            });
        }

        private void refuse() throws IOException {
            port = port();
            close();
        }

        private void accept() throws IOException {
            listen(port);
        }

        private int port;

        private void close() throws IOException {
            server.close();
            for (var socket : open) {
                socket.close();
            }
            open.clear();
        }
    }
}
