package com.fintech.payments.providers.spi;

import com.fintech.payments.shared.Market;

/**
 * Market to {@link ReturnStrategy}. Missing means that market cannot return yet, which
 * fails closed instead of guessing a mechanism inside the inbound aggregate.
 */
public interface ReturnStrategyCatalog {
    ReturnStrategy forMarket(Market market);
}
