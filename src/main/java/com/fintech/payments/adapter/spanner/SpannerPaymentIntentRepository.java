package com.fintech.payments.adapter.spanner;

import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.PaymentIntentState;
import com.fintech.payments.outbound.store.PaymentIntentRepository;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.google.cloud.spanner.Statement;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** {@code payment_intents}. */
final class SpannerPaymentIntentRepository extends SpannerVersionedStore<PaymentIntent> implements PaymentIntentRepository {
    private static final Duration KEPT = Duration.ofDays(90);

    SpannerPaymentIntentRepository(SpannerTransactions transactions, EventLog events) {
        super(transactions, events, "payment intent");
    }

    @Override
    public Optional<PaymentIntent> find(UUID id) {
        return load(id);
    }

    @Override
    Optional<PaymentIntent> load(UUID id) {
        return transactions.queryOne(
                Statement.newBuilder("SELECT * FROM payment_intents WHERE intent_id = @id").bind("id").to(id.toString()).build(),
                row -> PaymentIntent.reconstitute(
                        Columns.uuid(row, "intent_id"),
                        row.getLong("version"),
                        PaymentIntentState.valueOf(row.getString("state")),
                        Market.valueOf(row.getString("market")),
                        row.getString("caller_id"),
                        Columns.money(row),
                        Columns.json(row, "destination_details", Destination.class),
                        row.getString("channel"),
                        Columns.json(row, "policy_version_body", ConfigStamp.class),
                        row.getBoolean("route_available"),
                        Columns.uuid(row, "transfer_id"),
                        Columns.instant(row, "created_at"),
                        Columns.instant(row, "expires_at")
                ));
    }

    @Override
    void write(PaymentIntent next, PaymentIntent stored) {
        var row = row("payment_intents", stored)
                .set("intent_id").to(next.id().toString())
                .set("version").to(next.version())
                .set("state").to(next.state().name())
                .set("market").to(next.market().name())
                .set("caller_id").to(next.callerId())
                .set("destination_details").to(Columns.json(next.destination()))
                .set("channel").to(next.channel())
                .set("policy_version_body").to(Columns.json(next.stamp()))
                .set("route_available").to(next.routeAvailable())
                .set("transfer_id").to(Columns.text(next.transferId()))
                .set("created_at").to(Columns.timestamp(next.createdAt()))
                .set("expires_at").to(Columns.timestamp(next.expiresAt()))
                // Quotes are never read again after this; the transfer keeps what it needs.
                .set("row_expires_at").to(Columns.timestamp(next.expiresAt().plus(KEPT)));
        Columns.money(row, next.amount());
        transactions.write(row.build());
    }
}
