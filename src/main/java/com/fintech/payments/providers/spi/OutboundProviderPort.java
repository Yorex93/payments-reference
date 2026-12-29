package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

/**
 * What the outbound service is allowed to ask a scheme. {@code submit} is called only
 * after an attempt is stored as {@code SENDING}. {@code statusQuery} is how
 * {@code UNKNOWN} and {@code PENDING} are resolved later, and it must be safe to call
 * more than once. A call that takes too long is interrupted and counts as {@code Unknown}, so an
 * adapter must let an interrupt end it. A provider that has no record of a payment is {@code Unknown}
 * and not {@code Failed}, unless it guarantees that the request can no longer arrive: after a
 * {@code Failed} without moved money another provider is paid. Implementations live in the market packages; this port does not.
 */
public interface OutboundProviderPort {
    String providerCode();

    Market market();

    ProviderOutcome submit(ProviderSubmit request);

    ProviderOutcome statusQuery(ProviderStatusQuery query);
}
