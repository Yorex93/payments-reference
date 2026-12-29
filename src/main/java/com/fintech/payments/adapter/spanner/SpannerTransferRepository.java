package com.fintech.payments.adapter.spanner;

import com.fintech.payments.outbound.domain.Attempt;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code transfers} with its attempts. One query reads both, so a transfer
 * is never put together from two versions. Only changed children are written.
 */
final class SpannerTransferRepository extends SpannerVersionedStore<Transfer> implements TransferRepository {
    private static final String SELECT = """
            SELECT t.*,
              ARRAY(SELECT AS STRUCT a.* FROM transfer_attempts a
                    WHERE a.transfer_id = t.transfer_id ORDER BY a.sequence) AS attempts
            FROM transfers%s t WHERE\s""";
    /**
     * The index of unfinished work holds every column these queries need. The second hint is for the
     * emulator, which cannot work out that no NULL is asked for. Spanner ignores it.
     */
    private static final String OPEN = "@{FORCE_INDEX=idx_transfers_open, spanner_emulator.disable_query_null_filtered_index_check=true}";
    private static final String DISPUTED =
            "@{FORCE_INDEX=idx_transfer_attempts_disputed, spanner_emulator.disable_query_null_filtered_index_check=true}";

    SpannerTransferRepository(SpannerTransactions transactions, EventLog events) {
        super(transactions, events, "transfer");
    }

    @Override
    Optional<Transfer> load(UUID id) {
        return transactions.queryOne(select("", "t.transfer_id = @id").bind("id").to(id.toString()).build(), SpannerTransferRepository::transfer);
    }

    @Override
    public Optional<Transfer> findByIdempotency(String callerId, IdempotencyKey idempotencyKey) {
        return transactions.queryOne(select("", "t.caller_id = @caller AND t.idempotency_key = @key")
                .bind("caller").to(callerId).bind("key").to(idempotencyKey.value()).build(), SpannerTransferRepository::transfer);
    }

    @Override
    public Optional<Transfer> findByProviderReference(String providerReference) {
        return transactions.queryOne(select("", "t.provider_reference = @reference")
                .bind("reference").to(providerReference).build(), SpannerTransferRepository::transfer);
    }

    @Override
    public void eachDueForStatusCheck(Instant now, Consumer<UUID> action) {
        eachOpen("(next_status_check_at IS NULL OR next_status_check_at <= @time) ORDER BY next_status_check_at",
                now, EnumSet.of(TransferState.PENDING, TransferState.UNKNOWN), action);
    }

    @Override
    public Map<UUID, String> providersToAsk(List<UUID> transferIds) {
        var open = Arrays.stream(AttemptState.values()).filter(AttemptState::open).map(Enum::name).toList();
        var providers = new HashMap<UUID, String>();
        transactions.byKey(transferIds.stream().map(UUID::toString).toList(), ids -> Statement.newBuilder(
                        "SELECT transfer_id, provider_code FROM transfer_attempts WHERE transfer_id IN UNNEST(@ids) AND state IN UNNEST(@open)")
                        .bind("ids").toStringArray(ids).bind("open").toStringArray(open).build(),
                row -> Map.entry(Columns.uuid(row, "transfer_id"), row.getString("provider_code")),
                found -> providers.put(found.getKey(), found.getValue()));
        return providers;
    }

    @Override
    public void eachIdle(Set<TransferState> states, Instant since, Consumer<UUID> action) {
        eachOpen("updated_at <= @time", since, states, action);
    }

    @Override
    public void eachIdleTransfer(Set<TransferState> states, Instant since, Consumer<Transfer> action) {
        eachOpenTransfer("updated_at <= @time", since, states, action);
    }

    @Override
    public void eachOpenSince(Set<TransferState> states, Instant createdBy, Consumer<Transfer> action) {
        eachOpenTransfer("created_at <= @time", createdBy, states, action);
    }

    @Override
    public void eachDisputed(Consumer<Transfer> action) {
        transactions.eachByKey(Statement.of("SELECT DISTINCT transfer_id FROM transfer_attempts" + DISPUTED + " WHERE disputed IS NOT NULL"),
                ids -> select("", "t.transfer_id IN UNNEST(@ids)"
                        + " AND EXISTS (SELECT 1 FROM transfer_attempts d WHERE d.transfer_id = t.transfer_id AND d.disputed)")
                        .bind("ids").toStringArray(ids).build(),
                SpannerTransferRepository::transfer, action);
    }

    private void eachOpenTransfer(String condition, Instant time, Set<TransferState> states, Consumer<Transfer> action) {
        transactions.eachByKey(open(Statement.newBuilder(openIds(condition)), time, states),
                ids -> open(select("", "t.transfer_id IN UNNEST(@ids) AND t.state IN UNNEST(@states) AND t." + condition)
                        .bind("ids").toStringArray(ids), time, states),
                SpannerTransferRepository::transfer, action);
    }

    private void eachOpen(String condition, Instant time, Set<TransferState> states, Consumer<UUID> action) {
        transactions.each(open(Statement.newBuilder(openIds(condition)), time, states), row -> Columns.uuid(row, "transfer_id"), action);
    }

    private static String openIds(String condition) {
        return "SELECT transfer_id FROM transfers" + OPEN + " WHERE open_state IS NOT NULL AND open_state IN UNNEST(@states) AND " + condition;
    }

    private static Statement open(Statement.Builder query, Instant time, Set<TransferState> states) {
        return query.bind("states").toStringArray(states.stream().map(Enum::name).toList())
                .bind("time").to(Columns.timestamp(time)).build();
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<Transfer> action) {
        transactions.eachReadable(select("@{FORCE_INDEX=idx_transfers_updated}",
                "t.update_shard BETWEEN 0 AND 15 AND t.updated_at >= @since")
                .bind("since").to(Columns.timestamp(since)).build(), SpannerTransferRepository::transfer, action);
    }

    private static Statement.Builder select(String hint, String where) {
        return Statement.newBuilder(SELECT.formatted(hint) + where);
    }

    @Override
    void write(Transfer next, Transfer stored) {
        var row = row("transfers", stored)
                .set("transfer_id").to(next.id().toString())
                .set("version").to(next.version())
                .set("state").to(next.state().name())
                .set("caller_id").to(next.callerId())
                .set("idempotency_key").to(next.idempotencyKey().value())
                .set("payment_intent_id").to(next.paymentIntentId().toString())
                .set("market").to(next.market().name())
                .set("channel").to(next.channel())
                .set("profile").to(next.profile().name())
                .set("destination_details").to(Columns.json(next.destination()))
                .set("source_account_id").to(next.sourceAccountId())
                .set("provider_reference").to(next.providerReference())
                .set("policy_version_body").to(Columns.json(next.configStamp()))
                .set("failure_reason").to(next.failureReason())
                .set("next_status_check_at").to(Columns.timestamp(next.nextStatusCheckAt()))
                .set("created_at").to(Columns.timestamp(next.createdAt()))
                .set("updated_at").to(Columns.timestamp(next.updatedAt()));
        Columns.money(row, next.amount());
        transactions.write(row.build());
        for (var attempt : next.attempts()) {
            if (stored == null || !stored.attempts().contains(attempt)) {
                transactions.write(attempt(next.id(), attempt));
            }
        }
    }

    private static Mutation attempt(UUID transferId, Attempt attempt) {
        return Mutation.newInsertOrUpdateBuilder("transfer_attempts")
                .set("transfer_id").to(transferId.toString())
                .set("attempt_id").to(attempt.id().toString())
                .set("sequence").to(attempt.sequence())
                .set("provider_code").to(attempt.providerCode())
                .set("state").to(attempt.state().name())
                .set("provider_ref").to(attempt.providerRef())
                .set("outcome_body").to(Columns.json(attempt.outcome()))
                .set("created_at").to(Columns.timestamp(attempt.createdAt()))
                .set("updated_at").to(Columns.timestamp(attempt.updatedAt()))
                .build();
    }

    private static Transfer transfer(Struct row) {
        return Transfer.reconstitute(
                Columns.uuid(row, "transfer_id"),
                row.getLong("version"),
                TransferState.valueOf(row.getString("state")),
                row.getString("caller_id"),
                new IdempotencyKey(row.getString("idempotency_key")),
                Columns.uuid(row, "payment_intent_id"),
                Market.valueOf(row.getString("market")),
                row.getString("channel"),
                TransferProfile.valueOf(row.getString("profile")),
                Columns.money(row),
                Columns.json(row, "destination_details", Destination.class),
                row.getString("source_account_id"),
                row.getString("provider_reference"),
                Columns.json(row, "policy_version_body", ConfigStamp.class),
                row.getStructList("attempts").stream().map(SpannerTransferRepository::attempt).toList(),
                Columns.instant(row, "created_at"),
                Columns.instant(row, "updated_at"),
                Columns.string(row, "failure_reason"),
                Columns.instant(row, "next_status_check_at")
        );
    }

    private static Attempt attempt(Struct row) {
        return new Attempt(
                Columns.uuid(row, "attempt_id"),
                Math.toIntExact(row.getLong("sequence")),
                row.getString("provider_code"),
                AttemptState.valueOf(row.getString("state")),
                Columns.string(row, "provider_ref"),
                Columns.json(row, "outcome_body", ProviderOutcome.class),
                Columns.instant(row, "created_at"),
                Columns.instant(row, "updated_at")
        );
    }
}
