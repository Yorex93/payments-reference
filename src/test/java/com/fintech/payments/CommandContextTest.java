package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.store.InMemoryTransferRepository;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.ports.memory.InMemoryEventLog.RecordedEvent;
import com.fintech.payments.ports.memory.InMemoryEventLog;
import com.fintech.payments.providers.ng.AsyncNipProvider;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.providers.support.ScriptedOutboundProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.runtime.CorrelationContext;
import com.fintech.payments.runtime.DetachedProviderCall;
import com.fintech.payments.shared.Caller;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins who and what caused each event: every event names its command, the principal who
 * asked, a correlation id for the whole flow, and the command that triggered this one.
 */
class CommandContextTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());
    private static final Destination PAYEE = new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223");

    @Test
    void everyStepOfAConfirmIsItsOwnCommandInOneFlow() {
        var platform = platform(new SyncNipProvider("demo-ng-nip")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ref")));
        var transfer = confirm(platform);

        var commands = commandsOf(platform, transfer.id());
        assertEquals(List.of("CreateTransfer", "ReserveFunds", "StartAttempt", "RecordOutcome"),
                commands.stream().map(CommandContext::name).toList());
        assertEquals(4, commands.stream().map(CommandContext::commandId).distinct().count());
        assertEquals(1, commands.stream().map(CommandContext::correlationId).distinct().count());
        assertTrue(commands.stream().allMatch(command -> command.principal().equals(new Principal.ApiClient("demo-caller"))));
        assertNull(commands.getFirst().causationId());
    }

    @Test
    void correlationIdOfTheRequestReachesTheEvents() {
        var platform = platform(new SyncNipProvider("demo-ng-nip")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ref")));
        var transfer = CorrelationContext.call("demo-trace-1", () -> confirm(platform));

        assertEquals("demo-trace-1", commandsOf(platform, transfer.id()).getFirst().correlationId());
    }

    @Test
    void callbackIsItsOwnCommandFromTheProvider() {
        var platform = platform(new AsyncNipProvider("demo-ng-nip")
                .scriptSubmit(new ProviderOutcome.Accepted("demo-ack")));
        var transfer = confirm(platform);
        platform.callbacks().onOutboundCallback("demo-ng-nip", transfer.providerReference(), new ProviderOutcome.Succeeded("demo-ref"));

        var commands = commandsOf(platform, transfer.id());
        assertEquals(List.of("CreateTransfer", "ReserveFunds", "StartAttempt", "RecordOutcome", "RecordOutcome"),
                commands.stream().map(CommandContext::name).toList());
        assertEquals(new Principal.Provider("demo-ng-nip"), commands.getLast().principal());
    }

    @Test
    void statusCheckIsAttributedToTheScheduler() {
        var platform = platform(new AsyncNipProvider("demo-ng-nip")
                .scriptSubmit(new ProviderOutcome.Unknown("DEMO_TIMEOUT"))
                .scriptStatus(new ProviderOutcome.Succeeded("demo-ref")));
        var transfer = confirm(platform);
        platform.scheduler().runStatusChecks(Fixtures.CLOCK.instant().plusSeconds(10));

        var last = commandsOf(platform, transfer.id()).getLast();
        assertEquals("RecordOutcome", last.name());
        assertEquals(new Principal.SystemJob("scheduler"), last.principal());
    }

    @Test
    void returnTransferPointsBackAtTheRejectionThatCausedIt() {
        var provider = new SyncNipProvider("demo-ng-nip").scriptSubmit(new ProviderOutcome.Succeeded("demo-ref"));
        var platform = PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(provider)
                .inboundProvider(new NgPosInboundAdapter())
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .account(Market.NG, "demo-terminal", new ResolvedAccount(
                        "demo-terminal",
                        "demo-beneficiary",
                        new DestinationPolicy("POS_TERMINAL", "demo-owner", AcceptanceRequirement.MERCHANT_ACCEPTANCE, "demo-settlement")
                ))
                .build();
        var credit = platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE, Market.NG, NgPosInboundAdapter.METHOD, "demo-return-ref", AMOUNT, PAYEE,
                "demo-terminal", Fixtures.stamp(Market.NG), Fixtures.CLOCK.instant()));
        platform.api().reject(credit.id(), credit.version(), "DEMO_REJECT");

        var rejection = commandsOf(platform, credit.id()).stream()
                .filter(command -> command.name().equals("BeginReturn")).findFirst().orElseThrow();
        var returned = platform.transfers().all().getFirst();
        var payout = commandsOf(platform, returned.id()).getFirst();
        assertEquals("CreateTransfer", payout.name());
        assertEquals(rejection.commandId(), payout.causationId());
        assertEquals(rejection.correlationId(), payout.correlationId());
        assertNotEquals(rejection.commandId(), payout.commandId());
    }

    @Test
    void savingOutsideACommandIsRejectedAndStoresNothing() {
        var events = new InMemoryEventLog();
        var transfers = new InMemoryTransferRepository(events);
        var received = Transfer.receive(UUID.randomUUID(), "demo-caller", new IdempotencyKey("demo-orphan"), Market.NG,
                "API", TransferProfile.CUSTOMER, AMOUNT, PAYEE, "demo-source-ng", Fixtures.stamp(Market.NG), Fixtures.CLOCK.instant());

        assertThrows(IllegalStateException.class, () -> transfers.insert(received));

        assertTrue(transfers.all().isEmpty());
        assertTrue(transfers.findByIdempotency("demo-caller", new IdempotencyKey("demo-orphan")).isEmpty());
        assertTrue(events.all().isEmpty());
    }

    @Test
    void commandFollowsWorkOntoVirtualThreads() {
        Fixtures.inCommand(() -> {
            var expected = Commands.current();
            assertSame(expected, DetachedProviderCall.start(Commands::current).join());
            return null;
        });
    }

    @Test
    void commandEndsWithItsWork() {
        Fixtures.inCommand(() -> null);

        assertThrows(IllegalStateException.class, Commands::current);
        assertFalse(CorrelationContext.bound());
    }

    @Test
    void failureOfTheWorkReachesTheCallerUnchanged() {
        var failure = new IllegalStateException("demo failure");

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> Fixtures.inCommand(() -> {
                    throw failure;
                })));
    }

    @Test
    void commandNeedsAPrincipal() {
        assertThrows(IllegalArgumentException.class, () -> new Principal.ApiClient(" "));
        assertThrows(IllegalArgumentException.class, () -> new Caller(null, "demo-correlation", null));
    }

    @Test
    void principalKindIsPartOfItsReference() {
        assertEquals("caller:scheduler", new Principal.ApiClient("scheduler").reference());
        assertEquals("system:scheduler", new Principal.SystemJob("scheduler").reference());
    }

    private static List<CommandContext> commandsOf(PaymentsComposition platform, UUID aggregateId) {
        return platform.events().recorded().stream()
                .filter(recorded -> recorded.event().aggregateId().equals(aggregateId))
                .map(RecordedEvent::command)
                .distinct()
                .toList();
    }

    private static Transfer confirm(PaymentsComposition platform) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.NG, "demo-caller", AMOUNT, PAYEE, "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(), "demo-caller", new IdempotencyKey("demo-command"), TransferProfile.CUSTOMER, "demo-source-ng", Market.NG));
    }

    private static PaymentsComposition platform(ScriptedOutboundProvider provider) {
        return PaymentsComposition.builder()
                .clock(Fixtures.CLOCK)
                .provider(provider)
                .policy(Fixtures.priority(Market.NG, true,
                        Fixtures.candidate(provider.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .build();
    }
}
