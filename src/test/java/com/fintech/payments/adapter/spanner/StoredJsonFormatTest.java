package com.fintech.payments.adapter.spanner;

import com.fintech.payments.inbound.domain.IncomingCreditEvent;
import com.fintech.payments.outbound.domain.PaymentIntentEvent;
import com.fintech.payments.outbound.domain.TransferEvent;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.ProviderOutcome;
import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Renaming a field in Java must not quietly make stored rows unreadable. */
class StoredJsonFormatTest {
    /**
     * If this fails, the stored format changed. Adding a field that may be missing is safe:
     * update the file. Anything else needs a new schema version or a migration first.
     */
    @Test
    void theStoredFormatIsTheOneOnRecord() throws Exception {
        var format = new TreeSet<String>();
        StoredJson.TYPES.forEach((name, type) -> format.add(name + " " + shape(type)));
        for (var events : List.of(TransferEvent.class, PaymentIntentEvent.class, IncomingCreditEvent.class)) {
            for (var event : events.getPermittedSubclasses()) {
                format.add("event " + event.getSimpleName() + " " + shape(event));
            }
        }

        assertEquals(Files.readString(Path.of("src/test/resources/stored-json-format.txt")).strip(), String.join("\n", format));
    }

    @Test
    void aStoredValueHasATypeAVersionAndReadsBack() {
        var destination = new Destination.NigerianBankAccount(new InstitutionId("demo-bank"), "0001112223");
        var json = StoredJson.write(destination);

        assertEquals("""
                {"type":"nigerian_bank_account","schema_version":1,\
                "data":{"institutionId":{"value":"demo-bank"},"accountNumber":"0001112223"}}""", json);
        assertEquals(destination, StoredJson.read(json, Destination.class));
    }

    @Test
    void aFieldFromANewerInstanceIsIgnoredButAnUnknownTypeOrVersionIsNot() {
        var newer = "{\"type\":\"unknown\",\"schema_version\":1,\"data\":{\"reason\":\"TIMEOUT\",\"added\":true}}";
        assertEquals(new ProviderOutcome.Unknown("TIMEOUT"), StoredJson.read(newer, ProviderOutcome.class));

        assertThrows(IllegalStateException.class, () -> StoredJson.read(newer.replace(":1,", ":2,"), ProviderOutcome.class));
        assertThrows(IllegalStateException.class, () -> StoredJson.read(newer.replace("\"unknown\"", "\"other\""), ProviderOutcome.class));
        assertThrows(IllegalArgumentException.class, () -> StoredJson.write("text"));
    }

    private static String shape(Type type) {
        if (type instanceof ParameterizedType list) {
            return "[" + shape(list.getActualTypeArguments()[0]) + "]";
        }
        var raw = (Class<?>) type;
        if (!raw.isRecord()) {
            return raw.isEnum() ? "enum" : raw.getSimpleName();
        }
        return Arrays.stream(raw.getRecordComponents())
                .map(field -> field.getName() + ":" + shape(field.getGenericType()))
                .collect(Collectors.joining(", ", "{", "}"));
    }
}
