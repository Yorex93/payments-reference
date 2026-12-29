package com.fintech.payments.adapter.spanner;

import com.google.api.gax.retrying.RetrySettings;
import com.google.cloud.NoCredentials;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerOptions;
import com.google.cloud.spanner.spi.v1.SpannerInterceptorProvider;

import java.time.Duration;
import java.util.List;

/**
 * Opens the client with deadlines. Its own run from half a minute to an hour, during which a request
 * would hold its thread and its customer. A commit that runs out of time counts as unclear, and
 * the command log is asked what became of it.
 */
public final class SpannerConnection {
    private SpannerConnection() {
    }

    /** @param emulatorHost blank for Cloud Spanner */
    public static Spanner open(DatabaseId database, String emulatorHost, Duration timeout) {
        var options = SpannerOptions.newBuilder().setProjectId(database.getInstanceId().getProject());
        if (!emulatorHost.isBlank()) {
            options.setEmulatorHost(emulatorHost).setCredentials(NoCredentials.getInstance());
        }
        var calls = options.getSpannerStubSettingsBuilder();
        calls.applyToAllUnaryMethods(call -> {
            call.setRetrySettings(within(call.getRetrySettings(), timeout));
            return null;
        });
        // Queries and reads arrive in pieces. This limits how long they are tried again; the interceptor limits each piece.
        for (var stream : List.of(calls.executeStreamingSqlSettings(), calls.streamingReadSettings())) {
            stream.setRetrySettings(within(stream.getRetrySettings(), timeout));
        }
        options.setInterceptorProvider(SpannerInterceptorProvider.createDefault().with(new EachPieceInTime(timeout)));
        return options.build().getService();
    }

    private static RetrySettings within(RetrySettings settings, Duration timeout) {
        return settings.toBuilder()
                .setInitialRpcTimeoutDuration(timeout)
                .setMaxRpcTimeoutDuration(timeout)
                .setTotalTimeoutDuration(timeout)
                .build();
    }
}
