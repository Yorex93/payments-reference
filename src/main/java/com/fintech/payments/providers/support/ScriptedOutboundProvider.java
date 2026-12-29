package com.fintech.payments.providers.support;

import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

/**
 * Queue of scripted outcomes for tests and the demo. Each {@code submit} consumes one
 * outcome so a failover scenario can hand the primary a definite failure and the
 * secondary a success. An empty queue throws rather than inventing {@code UNKNOWN},
 * because a missing script is a test bug, not a scheme timeout. Market providers extend
 * this so they do not reimplement that queue.
 */
public class ScriptedOutboundProvider implements OutboundProviderPort {
    private final String providerCode;
    private final Market market;
    private final Queue<ProviderOutcome> submissions = new ArrayDeque<>();
    private ProviderOutcome statusOutcome = new ProviderOutcome.Unknown("DEMO_NO_STATUS");
    private int submitCount;
    private int statusCount;
    private final List<ProviderSubmit> submits = new ArrayList<>();
    private final List<ProviderStatusQuery> statusQueries = new ArrayList<>();

    public ScriptedOutboundProvider(String providerCode, Market market) {
        if (providerCode == null || providerCode.isBlank() || market == null) {
            throw new IllegalArgumentException("provider identity is required");
        }
        this.providerCode = providerCode;
        this.market = market;
    }

    public ScriptedOutboundProvider scriptSubmit(ProviderOutcome... outcomes) {
        synchronized (this) {
            submissions.addAll(List.of(outcomes));
        }
        return this;
    }

    public ScriptedOutboundProvider scriptStatus(ProviderOutcome outcome) {
        synchronized (this) {
            this.statusOutcome = outcome;
        }
        return this;
    }

    @Override
    public String providerCode() {
        return providerCode;
    }

    @Override
    public Market market() {
        return market;
    }

    @Override
    public synchronized ProviderOutcome submit(ProviderSubmit request) {
        submitCount++;
        submits.add(request);
        if (submissions.isEmpty()) {
            throw new IllegalStateException("no scripted submit outcome for " + providerCode);
        }
        return submissions.remove();
    }

    @Override
    public synchronized ProviderOutcome statusQuery(ProviderStatusQuery query) {
        statusCount++;
        statusQueries.add(query);
        return statusOutcome;
    }

    public synchronized int submitCount() {
        return submitCount;
    }

    public synchronized int statusCount() {
        return statusCount;
    }

    public synchronized List<ProviderSubmit> submits() {
        return List.copyOf(submits);
    }

    public synchronized List<ProviderStatusQuery> statusQueries() {
        return List.copyOf(statusQueries);
    }
}
