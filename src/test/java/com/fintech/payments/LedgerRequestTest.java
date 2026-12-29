package com.fintech.payments;

import com.fintech.payments.adapter.formance.FormanceCoreBanking;
import com.fintech.payments.adapter.web.staff.StaffPostingController;
import com.fintech.payments.ports.FailingPostings;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.OutboxIntent;
import com.fintech.payments.ports.UndeliveredMessages;
import com.fintech.payments.ports.memory.InMemoryOutbox;
import com.fintech.payments.shared.CommandContext;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.Principal;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Staff book a posting by hand from what this list says, so it has to say all of it. */
class LedgerRequestTest {
    private static final Money AMOUNT = new Money(5_000, Market.NG.currency());
    private static final CommandContext COMMAND = new CommandContext(UUID.randomUUID(), "DemoCommand", new Principal.SystemJob("test"), "demo-trace", null);

    private final UUID id = UUID.randomUUID();
    private final TestClock clock = new TestClock();
    private final InMemoryOutbox outbox = new InMemoryOutbox(clock);
    private final FormanceCoreBanking ledger = new FormanceCoreBanking(URI.create("http://127.0.0.1:1"), "demo", Duration.ofSeconds(1));
    private final StaffPostingController staff = new StaffPostingController(outbox, new FailingPostings(outbox, ledger));

    @Test
    void aFailingPostingIsListedWithTheRequestTheLedgerNeeds() {
        fail(new OutboxIntent.ReleaseHold(id, AMOUNT, "demo-source", "release:" + id));

        var listed = staff.failing().getFirst();

        assertEquals("release:" + id, listed.key());
        assertEquals(Map.of("reference", "release:" + id,
                "postings", List.of(Map.of("source", "transfers:" + id + ":hold", "destination", "customers:demo-source", "amount", 5_000L, "asset", "NGN/2")),
                "metadata", Map.of("operation", "RELEASE_HOLD", "account_ref", id.toString())), listed.ledgerRequest());
    }

    /** A customer can never be the one who is overdrawn. */
    @Test
    void onlyMoneyFromOutsideAndLossesMayOverdraw() {
        var hold = new OutboxIntent.CaptureHold(id, AMOUNT, null, "a");
        var settle = new OutboxIntent.Settle(id, AMOUNT, "demo-merchant", "b");
        var credit = new OutboxIntent.PostCredit(id, AMOUNT, "demo-customer", "c");
        var loss = new OutboxIntent.WriteOff(id, AMOUNT, "d");

        assertEquals(List.of(false, false, true, true), List.of(hold, settle, credit, loss).stream()
                .map(intent -> ledger.request(intent.posting()).containsKey("force")).toList());
    }

    @Test
    void aPaymentFromTheAccountOfALossMayNotOverdraw() {
        var payment = LedgerPosting.reserveHold("hold:" + id, id, AMOUNT, LedgerAccounts.lossOn(id));

        assertFalse(ledger.request(payment).containsKey("force"));
    }

    @Test
    void aMessageThatIsNoPostingHasNoRequest() {
        fail(new OutboxIntent.AcceptanceRequested(id, "demo-terminal", AMOUNT, clock.instant()));

        assertNull(staff.failing().getFirst().ledgerRequest());
    }

    private void fail(OutboxIntent intent) {
        outbox.append(intent, COMMAND);
        for (var attempt = 0; attempt < UndeliveredMessages.FAILING_AFTER; attempt++) {
            outbox.postpone(outbox.unpublished().getFirst(), clock.instant());
        }
    }
}
