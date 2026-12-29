package com.fintech.payments.ports;

import java.util.List;
import java.util.Map;

/** {@link UndeliveredMessages} for staff, with what the ledger is asked to book for each. */
public final class FailingPostings {
    private final UndeliveredMessages messages;
    private final CoreBankingPort ledger;

    public FailingPostings(UndeliveredMessages messages, CoreBankingPort ledger) {
        this.messages = messages;
        this.ledger = ledger;
    }

    public List<FailingPosting> list(int limit) {
        return messages.failing(limit).stream()
                .map(failing -> new FailingPosting(failing, failing.posting() == null ? null : ledger.request(failing.posting())))
                .toList();
    }

    /** @param request null if the message is not a posting, or if this release cannot read it */
    public record FailingPosting(UndeliveredMessages.Failing message, Map<String, Object> request) {
    }
}
