package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.LedgerKeys;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.TransferProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A book transfer moves money between our own accounts, so the recipient has to be one of them. */
class BookTransferTest {
    private final SyncNipProvider nip = new SyncNipProvider("demo-ng-nip");
    private final PaymentsComposition platform = PaymentsComposition.builder()
            .clock(new TestClock())
            .provider(nip)
            .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
            .account(Market.NG, "0001112223", account(AcceptanceRequirement.NONE))
            .account(Market.NG, "terminal", account(AcceptanceRequirement.MERCHANT_ACCEPTANCE))
            .build();

    @Test
    void theOwnerOfTheAccountNumberIsPaidAsForAnyOtherCredit() {
        var transfer = send(Fixtures.NG_BANK, "0001112223");

        assertEquals(TransferState.COMPLETED, transfer.state());
        assertEquals("demo-owner-account", platform.ledger().find(LedgerKeys.post(transfer.id())).orElseThrow().accountRef());
        assertEquals("demo-owner-account", platform.internalCredits().all().getFirst().destinationAccountRef());
    }

    @Test
    void anAccountNobodyHasIsRefusedBeforeAnyMoneyIsHeld() {
        refused("RECIPIENT_NOT_OURS", send(Fixtures.NG_BANK, "nobody"));
    }

    @Test
    void anAccountAtAnotherBankIsNotOursWhateverItsNumber() {
        refused("RECIPIENT_NOT_OURS", send(new InstitutionId("demo-other-bank"), "0001112223"));
    }

    @Test
    void aTerminalStillNeedsItsMerchant() {
        refused("RECIPIENT_MUST_ACCEPT", send(Fixtures.NG_BANK, "terminal"));
    }

    private void refused(String reason, Transfer transfer) {
        assertEquals(TransferState.REJECTED, transfer.state());
        assertEquals(reason, transfer.failureReason());
        assertFalse(platform.ledger().applied(LedgerKeys.hold(transfer.id())));
        assertTrue(platform.internalCredits().all().isEmpty());
    }

    private Transfer send(InstitutionId institution, String account) {
        var intent = platform.api().prepare(new PrepareCommand(Market.NG, "demo-caller", new Money(1_000, Market.NG.currency()),
                new Destination.NigerianBankAccount(institution, account), "API", Fixtures.stamp(Market.NG)));
        return platform.api().confirm(new ConfirmCommand(intent.id(), "demo-caller",
                new IdempotencyKey("demo-book"), TransferProfile.INTERNAL, "demo-source", Market.NG));
    }

    private static ResolvedAccount account(AcceptanceRequirement acceptance) {
        return new ResolvedAccount("demo", "demo-owner-account", new DestinationPolicy("DEMO", "demo-owner", acceptance, "demo-settlement"));
    }
}
