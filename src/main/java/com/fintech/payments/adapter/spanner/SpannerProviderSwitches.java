package com.fintech.payments.adapter.spanner;

import com.fintech.payments.ports.ProviderSwitches;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Value;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** {@code provider_switches}: one row per change, so the table is also the record of who did what. */
final class SpannerProviderSwitches implements ProviderSwitches {
    private static final Statement STOPPED = Statement.of("""
            SELECT provider_code FROM provider_switches AS latest
            WHERE stopped AND changed_at = (
                SELECT MAX(changed_at) FROM provider_switches WHERE provider_code = latest.provider_code)""");

    private final DatabaseClient database;

    SpannerProviderSwitches(DatabaseClient database) {
        this.database = database;
    }

    @Override
    public void record(String providerCode, boolean stopped, String actor, String reason) {
        database.write(List.of(Mutation.newInsertBuilder("provider_switches")
                .set("provider_code").to(providerCode)
                .set("changed_at").to(Value.COMMIT_TIMESTAMP)
                .set("stopped").to(stopped)
                .set("actor").to(actor)
                .set("reason").to(reason)
                .build()));
    }

    @Override
    public Set<String> stopped() {
        var found = new TreeSet<String>();
        try (var rows = database.singleUse().executeQuery(STOPPED)) {
            while (rows.next()) {
                found.add(rows.getString("provider_code"));
            }
        }
        return found;
    }
}
