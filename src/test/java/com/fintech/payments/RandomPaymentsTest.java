package com.fintech.payments;

import com.fintech.payments.inbound.app.StaffDecisionCommand;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.spi.ProviderStatusQuery;
import com.fintech.payments.providers.spi.ProviderSubmit;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Random payments through providers that answer vaguely, late, twice, and out of order, on a
 * service that keeps crashing. Each provider knows whether it really paid, and in half of the runs
 * it now and then reports the opposite first, and staff may decide by that. Whatever happens, the books must agree in the end with
 * what was really paid, a second payment is booked as a loss, and nothing is left waiting. The
 * ledger fails now and then too.
 *
 * <p>A failure names its seed. Running that seed again nearly always repeats it; only ids and the
 * order in which background threads run are not under its control.
 */
class RandomPaymentsTest {
    private static final int RUNS_PER_BLOCK = Integer.getInteger("payments.test.histories", 100);
    private static final int STEPS = 40;
    private static final List<String> COMMANDS = List.of("CreateTransfer", "ReserveFunds", "StartAttempt", "RecordOutcome", "FailTransfer",
            "ReleaseFunds", "NoteStatusCheck", "ReceiveCredit", "MatchAccount", "BlockCredit", "SendToReview", "CreditBeneficiary",
            "AwaitAcceptance", "AcceptCredit", "BeginReturn", "RecordReturn", "RetryReturn", "ReleaseHeldCredit");

    @Execution(ExecutionMode.CONCURRENT)
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void theBooksAgreeWithWhatReallyHappened(int block) {
        for (var seed = block * RUNS_PER_BLOCK; seed < (block + 1) * RUNS_PER_BLOCK; seed++) {
            try {
                new Run(seed).play();
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError("seed " + seed + ": " + failure.getMessage(), failure);
            }
        }
    }

    private static final class Run {
        private final Random random;
        private final TestClock clock = new TestClock();
        private final CrashAfter crash = new CrashAfter();
        private final List<TruthfulProvider> providers;
        private final PaymentsComposition platform;
        private final boolean wrongAtFirst;
        private int payments;
        private final Map<String, String> notified = new HashMap<>();
        private final InMemoryCoreBanking books = new InMemoryCoreBanking();
        private boolean shaky = true;
        private final boolean mostlyReturns;

        private Run(int seed) {
            random = new Random(seed);
            wrongAtFirst = seed % 2 == 1;
            mostlyReturns = seed % 5 < 2;
            providers = List.of(new TruthfulProvider("demo-ng-one", random, wrongAtFirst), new TruthfulProvider("demo-ng-two", random, wrongAtFirst));
            var builder = PaymentsComposition.builder().clock(clock).interceptor(crash).ledger(shakyLedger()).inboundProvider(new NgPosInboundAdapter());
            providers.forEach(builder::provider);
            platform = builder
                    .policy(Fixtures.priority(Market.NG, true,
                            Fixtures.candidate("demo-ng-one", Market.NG, Fixtures.NG_BANK, 0, 10),
                            Fixtures.candidate("demo-ng-two", Market.NG, Fixtures.NG_BANK, 1, 10)))
                    .account(Market.NG, "personal", account(AcceptanceRequirement.NONE))
                    .account(Market.NG, "terminal", account(AcceptanceRequirement.MERCHANT_ACCEPTANCE))
                    .build();
        }

        private void play() {
            platform.scheduler().compareWithLedger(); // the last one has to look at everything since
            for (var step = 0; step < STEPS; step++) {
                if (random.nextInt(3) == 0) {
                    crash.after(COMMANDS.get(random.nextInt(COMMANDS.size())));
                }
                surviving(this::somethingHappens);
            }
            crash.after(null);
            finish();
            check();
            assertEquals(0, platform.scheduler().compareWithLedger(), () -> platform.ledgerDifferences().open(10).toString());
        }

        private void somethingHappens() {
            switch (random.nextInt(mostlyReturns ? 16 : 10)) {
                case 0, 1 -> pay();
                case 2, 3 -> receive();
                case 4 -> callBack();
                case 5 -> decide();
                case 6 -> clock.advance(Duration.ofMinutes(1 + random.nextInt(30)));
                case 9, 10 -> resolveOne();
                case 11, 12 -> rejectOne();
                case 13, 14 -> callBack();
                case 15 -> {
                    clock.advance(Duration.ofMinutes(20)); // a failed return is tried again
                    work();
                }
                default -> work();
            }
        }

        private void pay() {
            var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000 + random.nextInt(9_000),
                    Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, random.nextBoolean() ? "personal" : "nobody"), "API", Fixtures.stamp(Market.NG)));
            platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                    new IdempotencyKey("demo-" + payments++), random.nextInt(4) == 0 ? TransferProfile.INTERNAL : TransferProfile.CUSTOMER,
                    "demo-source", Market.NG));
        }

        private void receive() {
            platform.screening().setInbound(mostlyReturns ? ScreeningAdvice.ALLOW : ScreeningAdvice.values()[random.nextInt(ScreeningAdvice.values().length)]);
            var chosen = mostlyReturns ? "terminal" : List.of("personal", "terminal", "nobody", "late").get(random.nextInt(4));
            // A few repeat, as when a provider sends a notification twice.
            var reference = "demo-ref-" + (random.nextInt(4) == 0 ? random.nextInt(1 + payments) : payments++);
            var account = notified.computeIfAbsent(reference, _ -> chosen);
            platform.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, reference,
                    new Money(5_000, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887"),
                    account, Fixtures.stamp(Market.NG), clock.instant()));
        }

        /** Any provider may say something about any payment, true but possibly old news. */
        private void callBack() {
            pick(platform.transfers().all().stream().sorted(Comparator.comparing(transfer -> transfer.idempotencyKey().value())).toList()).ifPresent(transfer -> {
                var provider = providers.get(random.nextInt(providers.size()));
                provider.news(transfer.providerReference()).ifPresent(outcome ->
                        platform.callbacks().onOutboundCallback(provider.providerCode(), transfer.providerReference(), outcome));
            });
        }

        private void decide() {
            pick(platform.credits().all().stream().sorted(Comparator.comparing(IncomingCredit::providerRef)).toList()).ifPresent(credit -> {
                var decision = new StaffDecisionCommand(credit.id(), credit.version(), "demo-officer", "DEMO");
                switch (random.nextInt(6)) {
                    case 0 -> platform.api().accept(credit.id(), credit.version(), "demo-merchant");
                    case 1 -> platform.api().reject(credit.id(), credit.version(), "DEMO");
                    case 2 -> platform.staffCredits().release(decision);
                    case 3 -> platform.staffCredits().giveBack(decision);
                    case 4 -> platform.staffCredits().retryReturn(decision);
                    default -> platform.directory().bind(Market.NG, "late", account(AcceptanceRequirement.NONE));
                }
            });
        }

        private void rejectOne() {
            pick(platform.credits().all().stream().filter(credit -> credit.state() == IncomingCreditState.AWAITING_ACCEPTANCE)
                    .sorted(Comparator.comparing(IncomingCredit::providerRef)).toList())
                    .ifPresent(credit -> platform.api().reject(credit.id(), credit.version(), "DEMO"));
        }

        /** Staff go by the provider's statement, which is as wrong as the provider still is. */
        private void resolveOne() {
            pick(platform.staffTransfers().attention(100).stream().filter(waiting -> waiting.attemptId() != null).toList()).ifPresent(waiting -> {
                var transfer = platform.transfers().get(waiting.transferId());
                platform.staffTransfers().resolve(Fixtures.found(platform.transfers(), transfer.id(), waiting.attemptId(), "demo-officer",
                        provider(waiting.providerCode()).statement(transfer.providerReference()), "demo-statement"));
            });
        }

        private void work() {
            platform.scheduler().runStatusChecks(clock.instant());
            platform.scheduler().resumeStuckTransfers();
            platform.scheduler().resumeStuckCredits();
            platform.scheduler().expireAcceptances(clock.instant());
            platform.workers().relayOutbox();
        }

        /** The crashes stop, providers find their answers, and staff work through both queues. */
        private void finish() {
            providers.forEach(TruthfulProvider::becomeClear);
            shaky = false;
            for (var hour = 0; hour < 72; hour++) {
                clock.advance(Duration.ofHours(1));
                reconcile();
                work();
                for (var waiting : platform.staffTransfers().attention(100)) {
                    var transfer = platform.transfers().get(waiting.transferId());
                    platform.staffTransfers().resolve(Fixtures.found(platform.transfers(), transfer.id(), waiting.attemptId(), "demo-officer",
                            provider(waiting.providerCode()).paid(transfer.providerReference()), "demo-statement"));
                }
                for (var waiting : platform.staffCredits().attention(100)) {
                    var decision = new StaffDecisionCommand(waiting.creditId(), waiting.version(), "demo-officer", "DEMO");
                    switch (waiting.reason()) {
                        case NO_ACCOUNT, IN_REVIEW, BLOCKED -> platform.staffCredits().giveBack(decision);
                        case RETURN_FAILED -> platform.staffCredits().retryReturn(decision);
                        case RETURN_UNCLEAR -> { } // its payout is in the other queue
                    }
                }
            }
        }

        /** Each provider's statement corrects what it had said before. */
        private void reconcile() {
            for (var transfer : platform.transfers().all()) {
                for (var provider : providers) {
                    provider.news(transfer.providerReference()).ifPresent(outcome ->
                            platform.callbacks().onOutboundCallback(provider.providerCode(), transfer.providerReference(), outcome));
                }
            }
        }

        private void check() {
            assertEquals(0, platform.workers().backlog().messages(), "everything owed to the ledger was delivered");
            for (var transfer : platform.transfers().all()) {
                check(transfer);
            }
            for (var credit : platform.credits().all()) {
                check(credit);
            }
        }

        private void check(Transfer transfer) {
            if (transfer.profile() == TransferProfile.INTERNAL) {
                checkBookTransfer(transfer);
                return;
            }
            var paid = paid(transfer);
            if (transfer.profile() != TransferProfile.RETURN) {
                assertEquals(paid, booked(transfer), "paid and booked: " + transfer);
            }
            if (wrongAtFirst) {
                return;
            }
            assertTrue(paid <= 1, "paid by two providers: " + transfer);
            assertEquals(paid == 1 ? TransferState.COMPLETED : TransferState.FUNDS_RELEASED, transfer.state(), transfer::toString);
            assertEquals(paid == 1, books.applied(LedgerKeys.post(transfer.id())), "captured: " + transfer);
            assertNotEquals(paid == 1, books.applied(LedgerKeys.release(transfer.id())), "released: " + transfer);
        }

        private long paid(Transfer transfer) {
            return providers.stream().filter(provider -> provider.paid(transfer.providerReference())).count();
        }

        /** What the ledger says left through a scheme for this transfer. */
        private long booked(Transfer transfer) {
            return (books.applied(LedgerKeys.post(transfer.id())) ? 1 : 0)
                    - (books.applied(LedgerKeys.refund(transfer.id())) ? 1 : 0)
                    + posted("WRITE_OFF", transfer.id().toString()) - posted("WRITE_OFF_REVERSED", transfer.id().toString());
        }

        private long posted(String operation, String account) {
            return books.receipts().stream().filter(posting -> posting.operation().equals(operation) && posting.accountRef().equals(account)).count();
        }

        private void checkBookTransfer(Transfer transfer) {
            var ours = transfer.destination().identifier().equals("personal");
            assertEquals(ours ? TransferState.COMPLETED : TransferState.REJECTED, transfer.state(), transfer::toString);
            assertEquals(ours, books.applied(LedgerKeys.hold(transfer.id())), "held: " + transfer);
            assertEquals(ours, books.find(LedgerKeys.post(transfer.id()))
                    .filter(posting -> posting.accountRef().equals("demo-beneficiary")).isPresent(), "paid to the owner: " + transfer);
            assertEquals(ours ? 1 : 0, platform.internalCredits().all().stream()
                    .filter(credit -> credit.sourceTransferId().equals(transfer.id())).count(), "recorded once: " + transfer);
        }

        /** Fails now and then, before it has done what was asked or after. */
        private CoreBankingPort shakyLedger() {
            return (CoreBankingPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CoreBankingPort.class}, (_, method, args) -> {
                var trouble = shaky ? random.nextInt(12) : 2;
                if (trouble == 0) {
                    throw new LedgerAway();
                }
                try {
                    var answer = method.invoke(books, args);
                    if (trouble == 1) {
                        throw new LedgerAway();
                    }
                    return answer;
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
            });
        }

        private void check(IncomingCredit credit) {
            var ledger = books;
            var returns = platform.transfers().all().stream()
                    .filter(transfer -> transfer.idempotencyKey().value().startsWith("return-transfer:" + credit.id())).toList();
            var payouts = returns.stream().mapToLong(this::paid).sum();
            var account = LedgerAccounts.returnOf(credit.id());
            assertEquals(0, ledger.balance(account), () -> "money left in the account of the return: " + credit + returns);
            assertEquals(payouts, returns.stream().mapToLong(this::booked).sum() + posted("SEND_RETURN", account) - posted("SEND_RETURN_REVERSED", account),
                    () -> "paid and booked: " + credit + returns);
            assertTrue(credit.state() == IncomingCreditState.CREDITED || credit.state() == IncomingCreditState.RETURNED, credit::toString);
            if (wrongAtFirst) {
                assertEquals(credit.state() == IncomingCreditState.RETURNED, payouts > 0, "the payer has it back: " + credit);
            } else {
                assertEquals(credit.state() == IncomingCreditState.RETURNED ? 1 : 0, payouts, "payouts to the payer: " + credit);
            }
            assertEquals(1, List.of(LedgerKeys.credit(credit.id()), LedgerKeys.escrow(credit.id())).stream().filter(ledger::applied).count(),
                    "the money came in once: " + credit);
            if (credit.state() == IncomingCreditState.CREDITED) {
                assertEquals(credit.escrowRef() != null, ledger.applied(LedgerKeys.settle(credit.id())), "paid out of escrow: " + credit);
            }
        }

        private void surviving(Runnable step) {
            try {
                step.run();
            } catch (LedgerAway away) {
                // The caller gets an error. Recovery has to finish what was begun.
            } catch (CrashAfter.Crash crashed) {
                // The process is gone. What it had saved is all that the next step finds.
            }
        }

        private TruthfulProvider provider(String code) {
            return providers.stream().filter(provider -> provider.providerCode().equals(code)).findFirst().orElseThrow();
        }

        private <T> Optional<T> pick(List<T> all) {
            return all.isEmpty() ? Optional.empty() : Optional.of(all.get(random.nextInt(all.size())));
        }
    }

    private static ResolvedAccount account(AcceptanceRequirement acceptance) {
        return new ResolvedAccount("demo", "demo-beneficiary", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }

    /** Decides at once whether it pays, and may take its time to say so. It corrects a wrong answer sooner or later. */
    private static final class TruthfulProvider extends ScriptedOutboundProvider {
        private final Random random;
        private final Map<String, Boolean> truth = new HashMap<>();
        private final Set<String> misreported = new HashSet<>();
        private final boolean wrongAtFirst;
        private boolean clear;

        private TruthfulProvider(String code, Random random, boolean wrongAtFirst) {
            super(code, Market.NG);
            this.wrongAtFirst = wrongAtFirst;
            this.random = random;
        }

        @Override
        public synchronized ProviderOutcome submit(ProviderSubmit request) {
            if (truth.containsKey(request.providerReference())) {
                throw new AssertionError("sent twice to " + providerCode());
            }
            truth.put(request.providerReference(), random.nextBoolean());
            if (wrongAtFirst && !clear && random.nextInt(4) == 0) {
                misreported.add(request.providerReference());
            }
            return answer(request.providerReference());
        }

        @Override
        public synchronized ProviderOutcome statusQuery(ProviderStatusQuery query) {
            return answer(query.providerReference());
        }

        private ProviderOutcome answer(String reference) {
            var paid = truth.get(reference);
            if (paid == null) {
                return new ProviderOutcome.Unknown("NEVER_SEEN");
            }
            if (clear) {
                misreported.remove(reference);
            }
            var said = misreported.contains(reference) ? !paid : paid;
            var definite = said ? new ProviderOutcome.Succeeded("demo-paid") : new ProviderOutcome.Failed(false, "DECLINED");
            if (clear) {
                return definite;
            }
            if (random.nextInt(8) == 0) {
                misreported.remove(reference); // it has noticed
            }
            return switch (random.nextInt(6)) {
                case 0 -> new ProviderOutcome.Accepted("demo-ack");
                case 1 -> new ProviderOutcome.Unknown("TIMEOUT");
                case 2 -> throw new IllegalStateException("connection reset");
                case 3 -> new ProviderOutcome.Failed(true, "CANNOT_TELL");
                default -> definite;
            };
        }

        private synchronized Optional<ProviderOutcome> news(String reference) {
            if (!truth.containsKey(reference)) {
                return Optional.empty();
            }
            try {
                return Optional.of(answer(reference));
            } catch (IllegalStateException silence) {
                return Optional.empty();
            }
        }

        private synchronized void becomeClear() {
            clear = true;
        }

        private synchronized boolean statement(String reference) {
            return misreported.contains(reference) != paid(reference);
        }

        private synchronized boolean paid(String reference) {
            return truth.getOrDefault(reference, false);
        }
    }

    private static final class LedgerAway extends RuntimeException {
    }
}
