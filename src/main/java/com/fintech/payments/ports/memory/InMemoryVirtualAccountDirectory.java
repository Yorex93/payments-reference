package com.fintech.payments.ports.memory;

import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.VirtualAccountDirectoryPort;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Directory double. Keys include the market so the same account-reference string in two
 * markets cannot resolve to one policy. A POS terminal is bound with
 * {@code MERCHANT_ACCEPTANCE}; a plain credit is bound with {@code NONE}.
 */
public final class InMemoryVirtualAccountDirectory implements VirtualAccountDirectoryPort {
    /** The demo institutions that stand for ourselves. */
    private static final Set<InstitutionId> OURS = Set.of(new InstitutionId("demo-ng-bank"), new InstitutionId("demo-ke-wallet"),
            new InstitutionId("demo-eg-bank"), new InstitutionId("demo-za-bank"));

    private final Map<String, ResolvedAccount> accounts = new ConcurrentHashMap<>();

    public void bind(Market market, String accountRef, ResolvedAccount account) {
        accounts.put(key(market, accountRef), account);
    }

    @Override
    public Optional<ResolvedAccount> resolve(Market market, String accountRef) {
        return Optional.ofNullable(accounts.get(key(market, accountRef)));
    }

    @Override
    public Optional<ResolvedAccount> resolve(Destination recipient) {
        return OURS.contains(recipient.institutionId()) ? resolve(recipient.market(), recipient.identifier()) : Optional.empty();
    }

    private static String key(Market market, String accountRef) {
        return market.name() + "|" + accountRef;
    }
}
