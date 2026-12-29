package com.fintech.payments;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;

/** One Formance Ledger on its own Postgres, shared by every test class in the run. */
public final class FormanceContainer {
    private static final Network NETWORK = Network.newNetwork();
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("ledger-db")
            .withDatabaseName("ledger")
            .withUsername("ledger")
            .withPassword("ledger");
    private static final GenericContainer<?> LEDGER = new GenericContainer<>("ghcr.io/formancehq/ledger:v2.4.19")
            .withNetwork(NETWORK)
            .dependsOn(POSTGRES)
            .withEnv("POSTGRES_URI", "postgresql://ledger:ledger@ledger-db:5432/ledger?sslmode=disable")
            .withEnv("AUTO_UPGRADE", "true")
            .withCommand("serve")
            .withExposedPorts(3068)
            .waitingFor(Wait.forHttp("/v2/_info"));

    private FormanceContainer() {
    }

    public static URI url() {
        LEDGER.start();
        return URI.create("http://" + LEDGER.getHost() + ":" + LEDGER.getMappedPort(3068));
    }
}
