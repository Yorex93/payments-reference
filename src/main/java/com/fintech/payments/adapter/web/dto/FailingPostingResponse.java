package com.fintech.payments.adapter.web.dto;

import com.fintech.payments.ports.FailingPostings;

import java.time.Instant;
import java.util.Map;

/**
 * An outbox message that keeps failing. {@code payment} is what waits behind it, such as {@code money:{id}}.
 *
 * @param key           the reference of the posting in the ledger, or null if this is not a posting
 * @param ledgerRequest what the ledger is asked to book, word for word, or null in the same case
 */
public record FailingPostingResponse(
        String id, String payment, String what, int attempts, Instant since, String key, Map<String, Object> ledgerRequest
) {
    public static FailingPostingResponse from(FailingPostings.FailingPosting failing) {
        var message = failing.message();
        return new FailingPostingResponse(message.id().toString(), message.stream(), message.what(), message.attempts(), message.since(),
                message.posting() == null ? null : message.posting().key(), failing.request());
    }
}
