package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.ports.ProviderMessageLog;

import java.time.Instant;
import java.util.regex.Pattern;

/** A provider message that nobody has dealt with. Long numbers and the names in addresses are masked: the table has them in full. */
public record RefusedMessageResponse(String id, String path, int status, Instant refusedAt, String correlationId, String body) {
    private static final Pattern LONG_NUMBER = Pattern.compile("\\d{3,}(?=\\d{4})");
    /** The part before an @. It starts only where a word does, so a long body takes no longer than its length. */
    private static final Pattern NAME = Pattern.compile("(?<![^\\s\"@])[^\\s\"@]++(?=@)");

    public static RefusedMessageResponse from(ProviderMessageLog.Refused refused) {
        var message = refused.message();
        return new RefusedMessageResponse(message.id().toString(), message.path(), refused.status(), refused.refusedAt(),
                message.correlationId(), masked(message.body()));
    }

    private static String masked(String body) {
        return NAME.matcher(LONG_NUMBER.matcher(body).replaceAll("***")).replaceAll("***");
    }
}
