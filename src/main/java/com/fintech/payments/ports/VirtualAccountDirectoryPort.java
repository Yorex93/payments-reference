package com.fintech.payments.ports;

import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.Market;

import java.util.Optional;

/**
 * Resolves the account reference on an inbound notification. An unknown reference leaves
 * the credit in {@code RECEIVED} rather than crediting a guess. POS virtual accounts are
 * registered here with {@code MERCHANT_ACCEPTANCE}.
 */
public interface VirtualAccountDirectoryPort {
    Optional<ResolvedAccount> resolve(Market market, String accountRef);

    /**
     * Our account behind an address a customer wants to pay, or empty if it is held elsewhere.
     * Two institutions may use the same number, so an implementation must check the institution.
     */
    Optional<ResolvedAccount> resolve(Destination recipient);
}
