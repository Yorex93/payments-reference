package com.fintech.payments.roles;

import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.app.CreditsNeedingAttention;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.app.ExpireIncomingCreditCommand;
import com.fintech.payments.inbound.app.command.InboundProjections;
import com.fintech.payments.inbound.app.port.ExpireIncomingCreditUseCase;
import com.fintech.payments.inbound.app.port.RecoverIncomingCreditUseCase;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.inbound.store.IncomingCreditRepository;
import com.fintech.payments.inbound.store.InternalCreditRepository;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.app.TransfersNeedingAttention;
import com.fintech.payments.outbound.app.command.OutboundProjections;
import com.fintech.payments.outbound.app.port.QueryProviderStatusUseCase;
import com.fintech.payments.outbound.app.port.RecoverTransferUseCase;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.outbound.store.TransferRepository;
import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.JobPositions;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.projection.CustomerPaymentDriftRepair;
import com.fintech.payments.runtime.InParallel;
import com.fintech.payments.shared.UnreadableRowsException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * {@code payments-scheduler}: the polls that must not be request-path work. The stores stream
 * what is due and a fixed number run at once, so a backlog costs time and not memory. Work
 * that fails is logged and is still due next time.
 *
 * <p>A status check never releases a hold by itself. An acceptance timeout takes the same
 * path as a rejection, with the credit's current version, so a merchant who accepted in the
 * meantime wins. Drift repair rewrites missing or lagging {@code customer_payments} rows
 * through the projector the outbox uses. Several schedulers may run: they repeat each
 * other's questions, and the version checks keep them from repeating a payment.
 */
public final class PaymentsScheduler {
    static final int AT_ONCE = 32;
    /** The relay needs a moment. How far it is behind has a metric of its own. */
    private static final Duration LEDGER_GRACE = Duration.ofMinutes(15);
    /** How long a scheduler that died in the middle of a job keeps the others from it. */
    private static final Duration JOB_LEASE = Duration.ofMinutes(30);
    private static final String COMPARE_WITH_LEDGER = "compare-with-ledger";
    private static final String REPAIR_CUSTOMER_PAYMENTS = "repair-customer-payments";
    /** The jobs that go on from where the last run ended. */
    public static final List<String> CONTINUED_JOBS = List.of(COMPARE_WITH_LEDGER, REPAIR_CUSTOMER_PAYMENTS);
    private static final Duration FIRST_LOOK_BACK = Duration.ofDays(1);
    /** A change is dated before it is committed, and clocks differ a little. */
    private static final Duration OVERLAP = Duration.ofMinutes(5);
    public static final Set<TransferState> TRANSFER_BETWEEN_STEPS = Collections.unmodifiableSet(EnumSet.of(
            TransferState.VALIDATED, TransferState.FUNDS_RESERVED, TransferState.SUBMITTED, TransferState.FAILED));
    public static final Set<IncomingCreditState> CREDIT_BETWEEN_STEPS = Collections.unmodifiableSet(EnumSet.of(
            IncomingCreditState.RECEIVED, IncomingCreditState.SCREENING, IncomingCreditState.RETURN_PENDING));

    private final StatusChecks statusChecks;
    private final RecoverTransferUseCase recoverTransfer;
    private final RecoverIncomingCreditUseCase recoverCredit;
    private final ExpireIncomingCreditUseCase expireCredit;
    private final TransferRepository transfers;
    private final IncomingCreditRepository credits;
    private final InternalCreditRepository internalCredits;
    private final CustomerPaymentDriftRepair driftRepair;
    private final CreditsNeedingAttention attention;
    private final TransfersNeedingAttention transferAttention;
    private final LedgerCheck ledgerCheck;
    private final LedgerDifferences differences;
    private final JobPositions jobs;
    private final String owner = "scheduler-" + UUID.randomUUID();
    private final Clock clock;
    private final Duration recoverAfter;

    /**
     * @param questionsAtOnce how many status queries a provider takes at once, by its code
     * @param recoverAfter    how long a payment must be untouched before it counts as stuck
     */
    public PaymentsScheduler(
            QueryProviderStatusUseCase statusQuery,
            ToIntFunction<String> questionsAtOnce,
            RecoverTransferUseCase recoverTransfer,
            RecoverIncomingCreditUseCase recoverCredit,
            ExpireIncomingCreditUseCase expireCredit,
            TransferRepository transfers,
            IncomingCreditRepository credits,
            InternalCreditRepository internalCredits,
            CustomerPaymentDriftRepair driftRepair,
            CreditsNeedingAttention attention,
            TransfersNeedingAttention transferAttention,
            LedgerCheck ledgerCheck,
            LedgerDifferences differences,
            JobPositions jobs,
            Clock clock,
            Duration recoverAfter
    ) {
        this.statusChecks = new StatusChecks(transfers, statusQuery, questionsAtOnce);
        this.recoverTransfer = recoverTransfer;
        this.recoverCredit = recoverCredit;
        this.expireCredit = expireCredit;
        this.transfers = transfers;
        this.credits = credits;
        this.internalCredits = internalCredits;
        this.driftRepair = driftRepair;
        this.attention = attention;
        this.transferAttention = transferAttention;
        this.ledgerCheck = ledgerCheck;
        this.differences = differences;
        this.jobs = jobs;
        this.clock = clock;
        this.recoverAfter = recoverAfter;
    }

    public void runStatusChecks(Instant now) {
        statusChecks.start(now);
        statusChecks.await();
    }

    /** Does not wait for the answers, so that a provider that hangs does not keep the next run from the others. */
    public void startStatusChecks(Instant now) {
        statusChecks.start(now);
    }

    /** Asks no provider anything more. */
    public void stopStatusChecks() {
        statusChecks.stop();
    }

    /** Lets the answers that are on their way arrive, after {@link #stopStatusChecks}. */
    public void awaitLastStatusAnswers() {
        statusChecks.awaitLastAnswers();
    }

    /** Continues transfers that stopped between two steps. */
    public void resumeStuckTransfers() {
        eachStateByItself(TRANSFER_BETWEEN_STEPS, this::resumeStuckTransfers);
    }

    /**
     * Each state waits for something else: screening, the ledger, a provider. Give each a schedule of its
     * own, so that the payments of one that hangs hold up no others.
     */
    public void resumeStuckTransfers(TransferState state) {
        try (var work = new InParallel(AT_ONCE)) {
            transfers.eachIdle(Set.of(state), idleSince(), id -> work.run(id, () -> recoverTransfer.recover(id)));
        }
    }

    /** The inbound counterpart of {@link #resumeStuckTransfers()}. */
    public void resumeStuckCredits() {
        eachStateByItself(CREDIT_BETWEEN_STEPS, this::resumeStuckCredits);
    }

    public void resumeStuckCredits(IncomingCreditState state) {
        try (var work = new InParallel(AT_ONCE)) {
            credits.eachIdle(Set.of(state), idleSince(), id -> work.run(id, () -> recoverCredit.recover(id)));
        }
    }

    private static <S> void eachStateByItself(Set<S> states, Consumer<S> resume) {
        var all = new InParallel(states.size());
        try (all) {
            states.forEach(state -> all.run(state, () -> resume.accept(state)));
        }
        if (all.failures() > 0) {
            throw new IllegalStateException("the payments in " + all.failures() + " states could not be read");
        }
    }

    public void expireAcceptances(Instant now) {
        try (var work = new InParallel(AT_ONCE)) {
            credits.eachOverdue(now, id -> work.run(id, () -> fireAcceptanceTimeout(id, credits.get(id).version(), now)));
        }
    }

    public DecisionResult fireAcceptanceTimeout(UUID creditId, long expectedVersion, Instant now) {
        return expireCredit.expire(new ExpireIncomingCreditCommand(creditId, expectedVersion, now));
    }

    /** Repairs what changed since then. After a long outage, pass an earlier time once. */
    public RepairReport repairCustomerPayments(Instant since) {
        return repairCustomerPayments(since, () -> { });
    }

    private RepairReport repairCustomerPayments(Instant since, Runnable keepLease) {
        var missing = new AtomicInteger();
        var behind = new AtomicInteger();
        var work = new InParallel(AT_ONCE);
        Consumer<CustomerPaymentSnapshot> repair = snapshot -> {
            keepLease.run();
            work.run(snapshot.paymentId(), () -> {
                switch (repairOrTryAgain(snapshot)) {
                    case WAS_MISSING -> missing.incrementAndGet();
                    case WAS_BEHIND -> behind.incrementAndGet();
                    case CURRENT -> { }
                }
            });
        };
        try (work) {
            UnreadableRowsException.afterAll(
                    () -> transfers.eachUpdatedSince(since, transfer -> repair.accept(OutboundProjections.customerPayment(transfer))),
                    () -> credits.eachUpdatedSince(since, credit -> InboundProjections.customerPayments(credit).forEach(repair)),
                    () -> internalCredits.eachUpdatedSince(since, credit -> repair.accept(InboundProjections.customerPayment(credit))));
        }
        return new RepairReport(missing.get(), behind.get(), work.failures());
    }

    /** Once more, because one timeout would make the next run repeat every payment of this one. */
    private CustomerPaymentDriftRepair.Result repairOrTryAgain(CustomerPaymentSnapshot snapshot) {
        try {
            return driftRepair.repair(snapshot);
        } catch (RuntimeException failure) {
            return driftRepair.repair(snapshot);
        }
    }

    /** How many credits have waited too long for a person, by reason. */
    public Map<CreditAttention.Reason, Long> overdueCredits() {
        return attention.overdue();
    }

    /** How many transfers wait for a person because their provider does not settle them, by reason. */
    public Map<TransferAttention.Reason, Long> overdueTransfers() {
        return transferAttention.overdue();
    }

    /** @return how many payments do not agree with the ledger, whichever scheduler found them */
    public long compareWithLedger() {
        var until = clock.instant().minus(LEDGER_GRACE);
        fromLastTime(COMPARE_WITH_LEDGER, until, (from, keepLease) -> ledgerCheck.compare(from, until, keepLease));
        return differences.count();
    }

    /** Repairs what changed since the last run of any scheduler. */
    public void repairRecentCustomerPayments() {
        fromLastTime(REPAIR_CUSTOMER_PAYMENTS, clock.instant(), (from, keepLease) -> {
            var report = repairCustomerPayments(from, keepLease);
            if (report.failed() > 0) {
                throw new IllegalStateException(report.failed() + " customer payments could not be repaired");
            }
        });
    }

    /** How long ago the last change is that each job has dealt with. A job that has never finished is missing. */
    public Map<String, Duration> behind() {
        var behind = new HashMap<String, Duration>();
        for (var job : CONTINUED_JOBS) {
            jobs.position(job).ifPresent(position -> behind.put(job, Duration.between(position, clock.instant())));
        }
        return behind;
    }

    /** @param work gets the time to start from, and what to call before each step so that a long run keeps its lease */
    private void fromLastTime(String job, Instant until, BiConsumer<Instant, Runnable> work) {
        var first = until.minus(FIRST_LOOK_BACK);
        var from = jobs.begin(job, owner, JOB_LEASE, first);
        if (from.isEmpty()) {
            return; // another scheduler is at it
        }
        try {
            work.accept(from.get().minus(OVERLAP), leaseKeeper(job, first));
            jobs.done(job, owner, until);
        } catch (RuntimeException failure) {
            jobs.failed(job, owner);
            throw failure;
        }
    }

    /** Called by one thread. Asks the database only now and then. */
    private Runnable leaseKeeper(String job, Instant first) {
        var renewed = new AtomicReference<>(clock.instant());
        return () -> {
            var now = clock.instant();
            if (now.isBefore(renewed.get().plus(JOB_LEASE.dividedBy(3)))) {
                return;
            }
            if (jobs.begin(job, owner, JOB_LEASE, first).isEmpty()) {
                throw new IllegalStateException("another scheduler has taken over " + job);
            }
            renewed.set(now);
        };
    }

    private Instant idleSince() {
        return clock.instant().minus(recoverAfter);
    }

    public record RepairReport(int missing, int behind, int failed) {
    }
}
