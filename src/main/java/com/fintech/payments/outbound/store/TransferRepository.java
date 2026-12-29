package com.fintech.payments.outbound.store;

import java.util.function.Consumer;
import java.util.ArrayList;
import java.util.UUID;
import java.time.Instant;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.shared.IdempotencyKey;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Outbound persistence port. {@code insert} also throws {@code DuplicateKeyException} when
 * the caller already used the idempotency key. {@code findByIdempotency} is the confirm
 * replay lookup. {@code findByProviderReference} is how a callback finds the transfer from
 * the reference we minted, without trusting the provider to echo our id.
 */
public interface TransferRepository extends VersionedStore<Transfer> {
    Optional<Transfer> findByIdempotency(String callerId, IdempotencyKey idempotencyKey);

    Optional<Transfer> findByProviderReference(String providerReference);

    /**
     * Pending and unknown transfers whose next status check has come, longest due first. The methods named
     * {@code each} stream, so a large backlog does not fill the memory.
     */
    void eachDueForStatusCheck(Instant now, Consumer<UUID> action);

    /** Which provider still owes an answer, by transfer. Transfers that wait for none are left out. */
    Map<UUID, String> providersToAsk(List<UUID> transferIds);

    /** Transfers in these states that nothing has touched since then. */
    void eachIdle(Set<TransferState> states, Instant since, Consumer<UUID> action);

    /** The same with the transfers themselves, for whoever looks at all of them: one query and not one each. */
    void eachIdleTransfer(Set<TransferState> states, Instant since, Consumer<Transfer> action);

    /** Transfers in these unfinished states that were created at or before then. */
    void eachOpenSince(Set<TransferState> states, Instant createdBy, Consumer<Transfer> action);

    /** Transfers with a disputed attempt, finished ones included. Each is given once. */
    void eachDisputed(Consumer<Transfer> action);

    /** Rows changed at or after {@code since}, for repair jobs. */
    void eachUpdatedSince(Instant since, Consumer<Transfer> action);

    /** Everything. For tests and demos: a real table is too large to read. */
    default List<Transfer> all() {
        var all = new ArrayList<Transfer>();
        eachUpdatedSince(Instant.EPOCH, all::add);
        return all;
    }
}
