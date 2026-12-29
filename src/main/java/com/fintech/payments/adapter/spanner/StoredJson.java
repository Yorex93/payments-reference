package com.fintech.payments.adapter.spanner;

import com.fintech.payments.inbound.domain.ReturnPayouts;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.ProviderOutcome;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * What goes into JSON columns: a stable type name, a schema version, and the fields. The type
 * names are listed here, not taken from the classes, so renaming a class changes nothing
 * that is stored. {@code StoredJsonFormatTest} pins the field names the same way: a change
 * there means rows already written need a migration or a second version.
 */
final class StoredJson {
    static final int SCHEMA_VERSION = 1;
    static final Map<String, Class<? extends Record>> TYPES = Map.ofEntries(
            Map.entry("nigerian_bank_account", Destination.NigerianBankAccount.class),
            Map.entry("kenyan_mpesa_wallet", Destination.KenyanMpesaWallet.class),
            Map.entry("kenyan_paybill", Destination.KenyanPaybill.class),
            Map.entry("kenyan_till", Destination.KenyanTill.class),
            Map.entry("egyptian_iban", Destination.EgyptianIban.class),
            Map.entry("egyptian_ipa", Destination.EgyptianIpa.class),
            Map.entry("south_african_shap_id", Destination.SouthAfricanShapId.class),
            Map.entry("south_african_bank_account", Destination.SouthAfricanBankAccount.class),
            Map.entry("succeeded", ProviderOutcome.Succeeded.class),
            Map.entry("accepted", ProviderOutcome.Accepted.class),
            Map.entry("failed", ProviderOutcome.Failed.class),
            Map.entry("unknown", ProviderOutcome.Unknown.class),
            Map.entry("config_stamp", ConfigStamp.class),
            Map.entry("destination_policy", DestinationPolicy.class),
            Map.entry("capture_hold", OutboxIntent.CaptureHold.class),
            Map.entry("release_hold", OutboxIntent.ReleaseHold.class),
            Map.entry("post_credit", OutboxIntent.PostCredit.class),
            Map.entry("escrow", OutboxIntent.Escrow.class),
            Map.entry("settle", OutboxIntent.Settle.class),
            Map.entry("refund", OutboxIntent.Refund.class),
            Map.entry("return_payout_changed", OutboxIntent.ReturnPayoutChanged.class),
            Map.entry("return_payouts", ReturnPayouts.class),
            Map.entry("reverse_write_off", OutboxIntent.ReverseWriteOff.class),
            Map.entry("write_off", OutboxIntent.WriteOff.class),
            Map.entry("send_return", OutboxIntent.SendReturn.class),
            Map.entry("reverse_send_return", OutboxIntent.ReverseSendReturn.class),
            Map.entry("record_internal_credit", OutboxIntent.RecordInternalCredit.class),
            Map.entry("project", OutboxIntent.Project.class),
            Map.entry("project_customer", OutboxIntent.ProjectCustomer.class),
            Map.entry("acceptance_requested", OutboxIntent.AcceptanceRequested.class)
    );
    private static final Map<Class<?>, String> NAMES = TYPES.entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));
    /** A new field may appear while old instances are still running, so an unknown one is ignored. */
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private StoredJson() {
    }

    static String write(Object value) {
        if (value == null) {
            return null;
        }
        var name = NAMES.get(value.getClass());
        if (name == null) {
            throw new IllegalArgumentException(value.getClass().getSimpleName() + " has no stored form");
        }
        var stored = JSON.createObjectNode();
        stored.put("type", name).put("schema_version", SCHEMA_VERSION);
        stored.set("data", JSON.valueToTree(value));
        return JSON.writeValueAsString(stored);
    }

    static <T> T read(String json, Class<T> expected) {
        if (json == null) {
            return null;
        }
        var stored = JSON.readTree(json);
        var type = TYPES.get(stored.path("type").asString(""));
        if (type == null || stored.path("schema_version").asInt(0) != SCHEMA_VERSION) {
            throw new IllegalStateException("cannot read stored " + expected.getSimpleName() + " of type "
                    + stored.path("type") + " version " + stored.path("schema_version"));
        }
        return expected.cast(JSON.treeToValue(stored.get("data"), type));
    }

    /** An event's fields. Its type and schema version are columns of their own. */
    static String event(DomainEvent event) {
        return JSON.writeValueAsString(event);
    }
}
