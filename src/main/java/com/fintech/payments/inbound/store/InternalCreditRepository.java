package com.fintech.payments.inbound.store;

import java.util.function.Consumer;
import java.util.ArrayList;
import java.time.Instant;
import com.fintech.payments.inbound.domain.InternalCredit;
import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.shared.Change;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Book-transfer credits. {@code insert} must reject a second row for the same source transfer. */
public interface InternalCreditRepository extends VersionedStore<InternalCredit> {
    Optional<InternalCredit> findBySourceTransfer(UUID transferId);

    /** Rows changed at or after {@code since}, for repair jobs. */
    void eachUpdatedSince(Instant since, Consumer<InternalCredit> action);

    /** Everything. For tests and demos: a real table is too large to read. */
    default List<InternalCredit> all() {
        var all = new ArrayList<InternalCredit>();
        eachUpdatedSince(Instant.EPOCH, all::add);
        return all;
    }

    @Override
    default void update(Change<InternalCredit> change, long expectedVersion) {
        throw new UnsupportedOperationException("an internal credit never changes");
    }
}
