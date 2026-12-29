package com.fintech.payments.inbound.store;

import java.util.function.Consumer;
import java.util.Set;
import java.util.ArrayList;
import java.util.UUID;
import java.time.Instant;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.ports.VersionedStore;

import java.util.List;
import java.util.Optional;

/**
 * Inbound persistence port. {@code findByIngress} is the scheme dedupe lookup on
 * {@code (provider, providerRef)}. {@code insert} must reject a second row with that
 * pair even if the caller forgot to look first. {@code update} uses the same optimistic
 * version rule as transfers, which is the POS accept-versus-timeout fence.
 */
public interface IncomingCreditRepository extends VersionedStore<IncomingCredit> {
    Optional<IncomingCredit> findByIngress(String provider, String providerRef);

    /** Credits still waiting for the merchant after their deadline. Streams, like every {@code each} method. */
    void eachOverdue(Instant now, Consumer<UUID> action);

    /** Credits in these states that nothing has touched since then. */
    void eachIdle(Set<IncomingCreditState> states, Instant since, Consumer<UUID> action);

    /** The same with the credits themselves, for whoever looks at all of them: one query and not one each. */
    void eachIdleCredit(Set<IncomingCreditState> states, Instant since, Consumer<IncomingCredit> action);

    /** Rows changed at or after {@code since}, for repair jobs. */
    void eachUpdatedSince(Instant since, Consumer<IncomingCredit> action);

    /** Everything. For tests and demos: a real table is too large to read. */
    default List<IncomingCredit> all() {
        var all = new ArrayList<IncomingCredit>();
        eachUpdatedSince(Instant.EPOCH, all::add);
        return all;
    }
}
