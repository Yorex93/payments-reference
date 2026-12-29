package com.fintech.payments;

import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.AttemptState;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.ScreeningAdvice;
import com.fintech.payments.ports.ScreeningPort;
import com.fintech.payments.ports.memory.InMemoryCoreBanking;
import com.fintech.payments.ports.memory.InMemoryScreening;
import com.fintech.payments.ports.memory.InMemoryVirtualAccountDirectory;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.BoundedLookups;
import com.fintech.payments.runtime.OutsideCalls;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Something the service depends on stays away, or a worker does. Nobody is paid twice and somebody is told. */
class StuckPaymentTest {
    private final TestClock clock = new TestClock();
    private final CrashAfter crash = new CrashAfter();
    private final Pause pause = new Pause();
    private final BrokenScreening screening = new BrokenScreening();
    private final SyncNipProvider first = new SyncNipProvider("demo-ng-first");
    private final SyncNipProvider second = new SyncNipProvider("demo-ng-second");
    private final InMemoryCoreBanking ledger = new InMemoryCoreBanking();
    private boolean releaseFails;
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(clock).interceptor(crash).interceptor(pause).screening(screening).ledger(failingLedger())
            .provider(first).provider(second).inboundProvider(new NgPosInboundAdapter())
            .policy(Fixtures.priority(Market.NG, true,
                    Fixtures.candidate("demo-ng-first", Market.NG, Fixtures.NG_BANK, 0, 10),
                    Fixtures.candidate("demo-ng-second", Market.NG, Fixtures.NG_BANK, 1, 10)))
            .account(Market.NG, "0001112223", Fixtures.account("demo-recipient"))
            .account(Market.NG, "personal", new ResolvedAccount("demo", "demo-beneficiary",
                    new DestinationPolicy("DEMO", "demo-owner", AcceptanceRequirement.NONE, "demo-settlement")))
            .build();

    @Test
    void aTransferThatCannotBeScreenedIsReportedAndThenGivenUp() {
        screening.broken = true;
        assertThrows(IllegalStateException.class, this::pay);
        assertEquals(0, platform.scheduler().overdueTransfers().size(), "it has only just begun");

        after(Duration.ofHours(1));
        assertEquals("{STUCK=1}", platform.scheduler().overdueTransfers().toString());
        assertEquals("STUCK", platform.staffTransfers().attention(10).getFirst().reason().name());

        after(Duration.ofDays(1));
        var transfer = platform.transfers().all().getFirst();
        assertEquals(TransferState.REJECTED, transfer.state(), "nobody expects a payment from yesterday to leave now");
        assertFalse(ledger.applied(LedgerKeys.hold(transfer.id())));
    }

    @Test
    void aCreditThatCannotBeScreenedIsReportedAndThenDecidedByStaff() {
        screening.broken = true;
        assertThrows(IllegalStateException.class, () -> receive(5_000));

        after(Duration.ofHours(1));
        assertEquals("{STUCK=1}", platform.scheduler().overdueCredits().toString());

        after(Duration.ofDays(1));
        var credit = platform.credits().all().getFirst();
        assertEquals(IncomingCreditState.IN_REVIEW, credit.state());
        platform.workers().relayOutbox();
        assertTrue(ledger.applied(LedgerKeys.escrow(credit.id())), "the ledger knows about money the bank has");
    }

    /** Nobody expects a payment from days ago to leave now, whoever finds out that it had failed. */
    @Test
    void anOldPaymentThatTurnsOutUnpaidIsGivenUpAndNotSentElsewhere() {
        first.scriptSubmit(new ProviderOutcome.Unknown("TIMEOUT")).scriptStatus(new ProviderOutcome.Unknown("TIMEOUT"));
        second.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var transfer = pay();
        after(Duration.ofDays(3));

        platform.staffTransfers().resolve(Fixtures.found(platform.transfers(),
                transfer.id(), transfer.latestAttempt().id(), "demo-officer", false, "demo-statement"));

        assertEquals(0, second.submitCount());
        assertEquals(TransferState.FUNDS_RELEASED, platform.transfers().get(transfer.id()).state());
    }

    /** Between two of our own accounts too: the customer has seen for a day that nothing happened. */
    @Test
    void anOldBookTransferIsGivenUp() {
        crash.after("ReserveFunds");
        assertThrows(CrashAfter.Crash.class, () -> pay(TransferProfile.INTERNAL));
        after(Duration.ofHours(25));

        var transfer = platform.transfers().all().getFirst();
        assertEquals(TransferState.FUNDS_RELEASED, transfer.state());
        platform.workers().relayOutbox();
        assertTrue(ledger.applied(LedgerKeys.release(transfer.id())));
        assertFalse(ledger.applied(LedgerKeys.post(transfer.id())));
    }

    /** A business limit of its own: how long staff may take is another matter. */
    @Test
    void howLongAPaymentMayStillBeSentIsASetting() {
        var second = new SyncNipProvider("demo-ng-late").scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        var only = new SyncNipProvider("demo-ng-only").scriptSubmit(new ProviderOutcome.Unknown("TIMEOUT"));
        var strict = PaymentsComposition.builder().clock(clock).provider(only).provider(second)
                .giveUpSendingAfter(Duration.ofHours(6))
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(only.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10),
                        Fixtures.candidate(second.providerCode(), Market.NG, Fixtures.NG_BANK, 1, 10)))
                .build();
        var intent = strict.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        var transfer = strict.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey("demo-strict"), TransferProfile.CUSTOMER, "demo-source", Market.NG));
        clock.advance(Duration.ofHours(7));

        strict.staffTransfers().resolve(Fixtures.found(strict.transfers(),
                transfer.id(), transfer.latestAttempt().id(), "demo-officer", false, "demo-statement"));

        assertEquals(0, second.submitCount());
        assertEquals(TransferState.FUNDS_RELEASED, strict.transfers().get(transfer.id()).state());
    }

    @Test
    void screeningThatHangsIsNotWaitedForForever() {
        var hanging = new BoundedLookups((ScreeningPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ScreeningPort.class},
                (_, _, _) -> {
                    Thread.sleep(Duration.ofMinutes(1));
                    return null;
                }), new InMemoryVirtualAccountDirectory(), Duration.ofMillis(50), OutsideCalls.UNWATCHED);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThrows(RuntimeException.class,
                () -> hanging.screenOutbound(UUID.randomUUID(), new Money(1, Currency.NGN), Market.NG)));
    }

    @Test
    void aWorkerThatSleptTooLongDoesNotSend() {
        first.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid-twice"))
                .scriptStatus(new ProviderOutcome.Failed(false, "NOT_FOUND"));
        second.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        pause.after = "StartAttempt";
        pause.meanwhile = () -> after(Duration.ofMinutes(5));

        var transfer = pay();

        assertEquals(0, first.submitCount());
        assertEquals(1, second.submitCount());
        assertEquals(TransferState.COMPLETED, transfer.state());
        assertTrue(transfer.attempts().stream().noneMatch(attempt -> attempt.state() == AttemptState.DISPUTED));
    }

    /** This worker is slow to screen. Another recovers the transfer meanwhile and holds the money, just before this one refuses. */
    @Test
    void aHoldPlacedWhileAnotherWorkerRefusedIsGivenBackEvenIfTheLedgerFails() {
        var held = new CompletableFuture<Void>();
        var refused = new CompletableFuture<Void>();
        var other = new CompletableFuture<Void>();
        pause.before = "ReserveFunds";
        pause.meanwhile = () -> {
            held.complete(null);
            refused.join();
        };
        screening.whileScreening = () -> {
            Thread.ofVirtual().start(() -> {
                after(Duration.ofMinutes(5));
                other.complete(null);
            });
            held.join();
            screening.setOutbound(ScreeningAdvice.BLOCK);
        };
        releaseFails = true;

        var transfer = pay();
        refused.complete(null);
        other.join();
        assertEquals(TransferState.REJECTED, transfer.state());
        clock.advance(Duration.ofHours(1));
        platform.workers().relayOutbox();

        assertTrue(ledger.applied(LedgerKeys.release(transfer.id())));
    }

    /** Recovery tried the first provider while this worker was still placing the hold. */
    @Test
    void aWorkerThatMissedAnAttemptDoesNotRepeatIt() {
        first.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED")).scriptSubmit(new ProviderOutcome.Succeeded("demo-again"));
        second.scriptSubmit(new ProviderOutcome.Succeeded("demo-paid"));
        pause.after = "ReserveFunds";
        pause.meanwhile = () -> {
            crash.after("RecordOutcome");
            after(Duration.ofMinutes(5));
        };

        pay();
        assertEquals(1, first.submitCount());

        after(Duration.ofMinutes(5));
        assertEquals(1, first.submitCount());
        assertEquals(1, second.submitCount());
    }

    @Test
    void moneyIsNotCalledReleasedBeforeTheLedgerHasGivenItBack() {
        first.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        second.scriptSubmit(new ProviderOutcome.Failed(false, "DECLINED"));
        releaseFails = true;

        var transfer = pay();
        assertEquals(TransferState.FAILED, transfer.state());
        assertFalse(ledger.applied(LedgerKeys.release(transfer.id())));

        after(Duration.ofMinutes(5));
        assertEquals(TransferState.FUNDS_RELEASED, platform.transfers().get(transfer.id()).state());
        assertTrue(ledger.applied(LedgerKeys.release(transfer.id())));
    }

    @Test
    void theProvidersReferenceSurvivesAVagueAnswer() {
        first.scriptSubmit(new ProviderOutcome.Accepted("demo-scheme-ref")).scriptStatus(new ProviderOutcome.Unknown("TIMEOUT"));
        var transfer = pay();
        platform.callbacks().onOutboundCallback("demo-ng-first", transfer.providerReference(), new ProviderOutcome.Unknown("TIMEOUT"));

        assertEquals("demo-scheme-ref", platform.transfers().get(transfer.id()).latestAttempt().providerRef());
    }

    @Test
    void aReferenceThatComesBackWithAnotherAmountIsRefused() {
        var credit = receive(5_000);
        assertEquals(credit, receive(5_000));

        assertThrows(IllegalStateException.class, () -> receive(900_000));
        assertEquals(1, platform.credits().all().size());
    }

    private CoreBankingPort failingLedger() {
        return (CoreBankingPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CoreBankingPort.class}, (_, method, args) -> {
            if (method.getName().equals("releaseHold") && releaseFails) {
                releaseFails = false;
                throw new IllegalStateException("ledger is away");
            }
            try {
                return method.invoke(ledger, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
    }

    private void after(Duration time) {
        clock.advance(time);
        platform.scheduler().resumeStuckTransfers();
        platform.scheduler().resumeStuckCredits();
    }

    private Transfer pay() {
        return pay(TransferProfile.CUSTOMER);
    }

    private Transfer pay(TransferProfile profile) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey("demo-stuck"), profile, "demo-source", Market.NG));
    }

    private IncomingCredit receive(long amount) {
        return platform.callbacks().onInbound(new RawInboundMessage(NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD,
                "demo-ref", new Money(amount, Market.NG.currency()), new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0009998887"),
                "personal", Fixtures.stamp(Market.NG), clock.instant()));
    }

    private static final class BrokenScreening extends InMemoryScreening {
        private boolean broken;
        private volatile Runnable whileScreening = () -> { };

        @Override
        public ScreeningAdvice screenOutbound(UUID transferId, Money amount, Market market) {
            requireWorking();
            var hook = whileScreening;
            whileScreening = () -> { };
            hook.run();
            return super.screenOutbound(transferId, amount, market);
        }

        @Override
        public ScreeningAdvice screenInbound(UUID creditId, Money amount, Market market) {
            requireWorking();
            return super.screenInbound(creditId, amount, market);
        }

        private void requireWorking() {
            if (broken) {
                throw new IllegalStateException("screening is away");
            }
        }
    }
}
