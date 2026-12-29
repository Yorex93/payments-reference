package com.fintech.payments.adapter.spanner;

import com.fintech.payments.inbound.domain.CreditReturn;
import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.EventLog;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;
import com.google.cloud.spanner.Mutation;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** {@code incoming_credits} with its return, read together in one query. */
final class SpannerIncomingCreditRepository extends SpannerVersionedStore<IncomingCredit> implements IncomingCreditRepository {
    private static final String SELECT = """
            SELECT c.*,
              ARRAY(SELECT AS STRUCT r.* FROM credit_returns r WHERE r.credit_id = c.credit_id) AS returns
            FROM incoming_credits%s c WHERE\s""";
    /**
     * The index of unfinished work holds every column these queries need. The second hint is for the
     * emulator, which cannot work out that no NULL is asked for. Spanner ignores it.
     */
    private static final String OPEN = "@{FORCE_INDEX=idx_incoming_credits_open, spanner_emulator.disable_query_null_filtered_index_check=true}";

    SpannerIncomingCreditRepository(SpannerTransactions transactions, EventLog events) {
        super(transactions, events, "incoming credit");
    }

    @Override
    Optional<IncomingCredit> load(UUID id) {
        return transactions.queryOne(select("", "c.credit_id = @id").bind("id").to(id.toString()).build(), SpannerIncomingCreditRepository::credit);
    }

    @Override
    public Optional<IncomingCredit> findByIngress(String provider, String providerRef) {
        return transactions.queryOne(select("", "c.provider = @provider AND c.provider_ref = @reference")
                .bind("provider").to(provider).bind("reference").to(providerRef).build(), SpannerIncomingCreditRepository::credit);
    }

    @Override
    public void eachOverdue(Instant now, Consumer<UUID> action) {
        eachOpen("acceptance_deadline <= @time", now, Set.of(IncomingCreditState.AWAITING_ACCEPTANCE), action);
    }

    @Override
    public void eachIdle(Set<IncomingCreditState> states, Instant since, Consumer<UUID> action) {
        eachOpen("updated_at <= @time", since, states, action);
    }

    @Override
    public void eachIdleCredit(Set<IncomingCreditState> states, Instant since, Consumer<IncomingCredit> action) {
        var condition = "updated_at <= @time";
        transactions.eachByKey(open(Statement.newBuilder(openIds(condition)), since, states),
                ids -> open(select("", "c.credit_id IN UNNEST(@ids) AND c.state IN UNNEST(@states) AND c." + condition)
                        .bind("ids").toStringArray(ids), since, states),
                SpannerIncomingCreditRepository::credit, action);
    }

    private void eachOpen(String condition, Instant time, Set<IncomingCreditState> states, Consumer<UUID> action) {
        transactions.each(open(Statement.newBuilder(openIds(condition)), time, states), row -> Columns.uuid(row, "credit_id"), action);
    }

    private static String openIds(String condition) {
        return "SELECT credit_id FROM incoming_credits" + OPEN + " WHERE open_state IS NOT NULL AND open_state IN UNNEST(@states) AND " + condition;
    }

    private static Statement open(Statement.Builder query, Instant time, Set<IncomingCreditState> states) {
        return query.bind("states").toStringArray(states.stream().map(Enum::name).toList())
                .bind("time").to(Columns.timestamp(time)).build();
    }

    @Override
    public void eachUpdatedSince(Instant since, Consumer<IncomingCredit> action) {
        transactions.eachReadable(select("@{FORCE_INDEX=idx_incoming_credits_updated}",
                "c.update_shard BETWEEN 0 AND 15 AND c.updated_at >= @since")
                .bind("since").to(Columns.timestamp(since)).build(), SpannerIncomingCreditRepository::credit, action);
    }

    private static Statement.Builder select(String hint, String where) {
        return Statement.newBuilder(SELECT.formatted(hint) + where);
    }

    @Override
    void write(IncomingCredit next, IncomingCredit stored) {
        var row = row("incoming_credits", stored)
                .set("credit_id").to(next.id().toString())
                .set("version").to(next.version())
                .set("state").to(next.state().name())
                .set("market").to(next.market().name())
                .set("method").to(next.method())
                .set("provider").to(next.provider())
                .set("provider_ref").to(next.providerRef())
                .set("payer_details").to(Columns.json(next.payer()))
                .set("destination_account_ref").to(next.destinationAccountRef())
                .set("beneficiary_account_id").to(next.beneficiaryAccountId())
                .set("destination_policy").to(Columns.json(next.policy()))
                .set("policy_version_body").to(Columns.json(next.stamp()))
                .set("escrow_ref").to(next.escrowRef())
                .set("acceptance_deadline").to(Columns.timestamp(next.acceptanceDeadline()))
                .set("accepted_by").to(next.acceptedBy())
                .set("created_at").to(Columns.timestamp(next.createdAt()))
                .set("updated_at").to(Columns.timestamp(next.updatedAt()));
        Columns.money(row, next.amount());
        transactions.write(row.build());
        var creditReturn = next.creditReturn();
        if (creditReturn != null && (stored == null || !creditReturn.equals(stored.creditReturn()))) {
            var child = Mutation.newInsertOrUpdateBuilder("credit_returns")
                    .set("credit_id").to(next.id().toString())
                    .set("return_id").to(creditReturn.id().toString())
                    .set("reason").to(creditReturn.reason())
                    .set("mechanism").to(creditReturn.mechanism())
                    .set("state").to(creditReturn.state().name())
                    .set("return_transfer_id").to(Columns.text(creditReturn.returnTransferId()))
                    .set("scheme_message_type").to(creditReturn.schemeMessageType())
                    .set("provider_ref").to(creditReturn.providerRef())
                    .set("attempts").to(creditReturn.attempts())
                    .set("retry_at").to(Columns.timestamp(creditReturn.retryAt()))
                    .set("payouts").to(Columns.json(creditReturn.payouts()))
                    .set("updated_at").to(Columns.timestamp(next.updatedAt()));
            Columns.money(child, creditReturn.amount());
            transactions.write(child.build());
        }
    }

    private static IncomingCredit credit(Struct row) {
        var returns = row.getStructList("returns");
        return IncomingCredit.reconstitute(
                Columns.uuid(row, "credit_id"),
                row.getLong("version"),
                IncomingCreditState.valueOf(row.getString("state")),
                Market.valueOf(row.getString("market")),
                row.getString("method"),
                row.getString("provider"),
                row.getString("provider_ref"),
                Columns.money(row),
                Columns.json(row, "payer_details", Destination.class),
                row.getString("destination_account_ref"),
                Columns.string(row, "beneficiary_account_id"),
                Columns.json(row, "destination_policy", DestinationPolicy.class),
                Columns.string(row, "escrow_ref"),
                returns.isEmpty() ? null : creditReturn(returns.getFirst()),
                Columns.instant(row, "acceptance_deadline"),
                Columns.string(row, "accepted_by"),
                Columns.instant(row, "created_at"),
                Columns.instant(row, "updated_at"),
                Columns.json(row, "policy_version_body", ConfigStamp.class)
        );
    }

    /** Before payouts were stored, a return knew its latest one only. */
    private static ReturnPayouts payouts(Struct row) {
        var stored = Columns.json(row, "payouts", ReturnPayouts.class);
        if (stored != null) {
            return stored;
        }
        var latest = Columns.uuid(row, "return_transfer_id");
        return latest == null ? ReturnPayouts.NONE : new ReturnPayouts(List.of(new ReturnPayouts.Payout(latest,
                switch (CreditReturnState.valueOf(row.getString("state"))) {
                    case SUBMITTED, UNKNOWN -> ReturnPayouts.State.OPEN;
                    case COMPLETED -> ReturnPayouts.State.PAID;
                    case FUNDING, REQUESTED, FAILED, CANCELLED -> ReturnPayouts.State.FAILED;
                })));
    }

    private static CreditReturn creditReturn(Struct row) {
        return new CreditReturn(
                Columns.uuid(row, "return_id"),
                Columns.uuid(row, "credit_id"),
                Columns.money(row),
                row.getString("reason"),
                Columns.string(row, "mechanism"),
                CreditReturnState.valueOf(row.getString("state")),
                Columns.uuid(row, "return_transfer_id"),
                Columns.string(row, "scheme_message_type"),
                Columns.string(row, "provider_ref"),
                Math.toIntExact(row.getLong("attempts")),
                Columns.instant(row, "retry_at"),
                payouts(row)
        );
    }
}
