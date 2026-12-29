package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferEvent;
import com.fintech.payments.providers.ng.AsyncNipProvider;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.routing.ProviderCandidate;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.DomainEvent;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the event stream a consumer sees: every transfer version is described by an event
 * that says what happened, in version order, with no gaps.
 */
class TransferEventStreamTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());

    @Test
    void successfulTransferEmitsAnEventForEveryChange() {
        var platform = platform(true, new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-events-ref")));
        var transfer = confirm(platform, TransferProfile.CUSTOMER);

        assertStream(platform, transfer, List.of(
                "transfer.received",
                "transfer.validated",
                "transfer.funds_reserved",
                "transfer.attempt_started",
                "transfer.completed"
        ));
    }

    @Test
    void failoverEmitsTheFailedAttempt() {
        var platform = platform(true,
                new SyncNipProvider("demo-ng-nip-a").scriptSubmit(new ProviderOutcome.Failed(false, "DEMO_DECLINE")),
                new SyncNipProvider("demo-ng-nip-b").scriptSubmit(new ProviderOutcome.Succeeded("demo-events-ref")));
        var transfer = confirm(platform, TransferProfile.CUSTOMER);

        assertStream(platform, transfer, List.of(
                "transfer.received",
                "transfer.validated",
                "transfer.funds_reserved",
                "transfer.attempt_started",
                "transfer.attempt_failed",
                "transfer.attempt_started",
                "transfer.completed"
        ));
    }

    @Test
    void everyAttemptEventSaysWhyItsProviderWasChosen() {
        var platform = platform(true,
                new SyncNipProvider("demo-ng-nip-a").scriptSubmit(new ProviderOutcome.Failed(false, "DEMO_DECLINE")),
                new SyncNipProvider("demo-ng-nip-b").scriptSubmit(new ProviderOutcome.Succeeded("demo-events-ref")));
        var transfer = confirm(platform, TransferProfile.CUSTOMER);

        var started = platform.events().all().stream()
                .filter(TransferEvent.AttemptStarted.class::isInstance)
                .map(TransferEvent.AttemptStarted.class::cast)
                .filter(event -> event.aggregateId().equals(transfer.id()))
                .toList();
        assertEquals(List.of("demo-ng-nip-a", "demo-ng-nip-b"),
                started.stream().map(event -> event.routing().providerCode()).toList());
        assertEquals(List.of("demo-ng-nip-a", "demo-ng-nip-b"), started.getFirst().routing().rankedProviders());
    }

    @Test
    void exhaustedProvidersEmitFailureAndRelease() {
        var platform = platform(false, new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Failed(false, "DEMO_DECLINE")));
        var transfer = confirm(platform, TransferProfile.CUSTOMER);

        assertStream(platform, transfer, List.of(
                "transfer.received",
                "transfer.validated",
                "transfer.funds_reserved",
                "transfer.attempt_started",
                "transfer.attempt_failed",
                "transfer.failed",
                "transfer.funds_released"
        ));
    }

    @Test
    void unknownOutcomeAndItsStatusCheckAreEmitted() {
        var platform = platform(true, new AsyncNipProvider("demo-ng-nip-async")
                .scriptSubmit(new ProviderOutcome.Unknown("DEMO_TIMEOUT"))
                .scriptStatus(new ProviderOutcome.Unknown("DEMO_STILL_UNKNOWN")));
        var transfer = confirm(platform, TransferProfile.CUSTOMER);
        platform.scheduler().runStatusChecks(Fixtures.CLOCK.instant().plusSeconds(10));

        assertStream(platform, transfer, List.of(
                "transfer.received",
                "transfer.validated",
                "transfer.funds_reserved",
                "transfer.attempt_started",
                "transfer.outcome_unknown",
                "transfer.status_checked"
        ));
    }

    @Test
    void internalTransferCompletesWithoutAnAttemptEvent() {
        var platform = platform(true, new SyncNipProvider("demo-ng-nip-a"));
        var transfer = confirm(platform, TransferProfile.INTERNAL);

        assertStream(platform, transfer, List.of(
                "transfer.received",
                "transfer.validated",
                "transfer.funds_reserved",
                "transfer.completed"
        ));
    }

    private static void assertStream(PaymentsComposition platform, Transfer transfer, List<String> types) {
        var events = platform.events().all().stream()
                .filter(event -> event.aggregateId().equals(transfer.id()))
                .toList();
        assertEquals(types, events.stream().map(DomainEvent::type).toList());
        assertEquals(
                LongStream.range(0, types.size()).boxed().toList(),
                events.stream().map(DomainEvent::aggregateVersion).toList()
        );
    }

    private static Transfer confirm(PaymentsComposition platform, TransferProfile profile) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.NG,
                "demo-caller",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "MOBILE",
                Fixtures.stamp(Market.NG)
        ));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey("demo-events"),
                profile,
                "demo-source-ng",
                Market.NG
        ));
    }

    private static PaymentsComposition platform(boolean failover, ScriptedOutboundProvider... providers) {
        var builder = PaymentsComposition.builder().account(Market.NG, "0001112223", Fixtures.account("0001112223")).account(Market.NG, "0001112224", Fixtures.account("0001112224")).clock(Fixtures.CLOCK);
        var candidates = new ProviderCandidate[providers.length];
        for (var index = 0; index < providers.length; index++) {
            builder.provider(providers[index]);
            candidates[index] = Fixtures.candidate(providers[index].providerCode(), Market.NG, Fixtures.NG_BANK, index, 10L + index);
        }
        return builder.policy(Fixtures.priority(Market.NG, failover, candidates)).build();
    }
}
