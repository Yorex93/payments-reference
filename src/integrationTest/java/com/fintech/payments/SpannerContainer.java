package com.fintech.payments;

import com.fintech.payments.adapter.spanner.SpannerMigrations;
import com.google.cloud.NoCredentials;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.InstanceConfigId;
import com.google.cloud.spanner.InstanceId;
import com.google.cloud.spanner.InstanceInfo;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerOptions;
import org.testcontainers.gcloud.SpannerEmulatorContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** One Spanner emulator for the run. Every caller gets a database of its own, built by the real migrations. */
public final class SpannerContainer {
    private static final SpannerEmulatorContainer EMULATOR = new SpannerEmulatorContainer(
            DockerImageName.parse("gcr.io/cloud-spanner-emulator/emulator@sha256:c8e2ae8c8fe0bfd245651c8ed60f2f481263c59f338e393986f90c070eaae484"));
    private static final InstanceId INSTANCE = InstanceId.of("demo-project", "demo-instance");
    private static final AtomicInteger DATABASES = new AtomicInteger();
    private static Spanner spanner;
    private static DatabaseId latest;

    private SpannerContainer() {
    }

    public static synchronized DatabaseClient freshDatabase() {
        latest = emptyDatabase();
        new SpannerMigrations(spanner, latest).migrate();
        return spanner.getDatabaseClient(latest);
    }

    /** Without any table. */
    public static synchronized DatabaseId emptyDatabase() {
        try {
            if (spanner == null) {
                EMULATOR.start();
                spanner = SpannerOptions.newBuilder()
                        .setEmulatorHost(EMULATOR.getEmulatorGrpcEndpoint())
                        .setCredentials(NoCredentials.getInstance())
                        .setProjectId("demo-project")
                        .build()
                        .getService();
                spanner.getInstanceAdminClient().createInstance(InstanceInfo.newBuilder(INSTANCE)
                        .setInstanceConfigId(InstanceConfigId.of("demo-project", "emulator-config"))
                        .setDisplayName("demo")
                        .setNodeCount(1)
                        .build()).get();
            }
            var name = "payments" + DATABASES.incrementAndGet();
            spanner.getDatabaseAdminClient().createDatabase(INSTANCE.getInstance(), name, List.of()).get();
            return DatabaseId.of(INSTANCE, name);
        } catch (Exception failure) {
            throw new IllegalStateException("could not create a Spanner database", failure);
        }
    }

    public static String latestDatabase() {
        return latest.getName();
    }

    public static String emulatorHost() {
        return EMULATOR.getEmulatorGrpcEndpoint();
    }

    public static Spanner spanner() {
        return spanner;
    }
}
