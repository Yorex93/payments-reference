package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.Market;

import java.util.List;

/**
 * Turns a raw scheme notification into a {@code ReceiveCommand}. Validation that is
 * specific to a market (which address type, which method name) belongs in the adapter
 * that implements this, not in {@code IncomingCredit}. {@link #importBatch} is the same
 * normalisation applied to a file of batch items.
 */
public interface InboundProviderPort {
    String providerCode();

    Market market();

    ReceiveCommand normalize(RawInboundMessage message);

    default List<ReceiveCommand> importBatch(List<RawInboundMessage> items) {
        return items.stream().map(this::normalize).toList();
    }
}
