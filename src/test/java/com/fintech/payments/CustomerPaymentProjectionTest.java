package com.fintech.payments;

import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.CustomerPaymentSnapshot;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentKey;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.projection.CustomerPaymentProjector;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.CustomerStatusMapper;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.spi.OutboundProviderPort;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.roles.PaymentsComposition;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.TransferProfile;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins customer-payment projection: one leg for ordinary payments, two legs for a book
 * transfer, version-guarded upserts, and a status map that never leaks {@code UNKNOWN}.
 */
class CustomerPaymentProjectionTest {
    private static final Money AMOUNT = new Money(250_000, Market.NG.currency());

    @Test
    void submittedAndUnknownProjectToProcessing() {
        assertEquals(CustomerPaymentStatus.PROCESSING,
                CustomerStatusMapper.customerStatus(CustomerPaymentSource.TRANSFER, "SUBMITTED"));
        assertEquals(CustomerPaymentStatus.PROCESSING,
                CustomerStatusMapper.customerStatus(CustomerPaymentSource.TRANSFER, "UNKNOWN"));
        assertEquals(CustomerPaymentStatus.PROCESSING,
                CustomerStatusMapper.customerStatus(CustomerPaymentSource.CREDIT_RETURN, "UNKNOWN"));
        assertEquals(CustomerPaymentStatus.COMPLETED,
                CustomerStatusMapper.customerStatus(CustomerPaymentSource.TRANSFER, "COMPLETED"));
    }

    @Test
    void outboundAndInboundProjectOneLegAndInternalProjectsTwo() {
        var nip = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync-ref"));
        var platform = platform(nip);
        var outbound = confirm(platform, "demo-proj-1", TransferProfile.CUSTOMER, "demo-source-ng");
        var outboundRow = platform.customerPayments()
                .find(new CustomerPaymentKey(outbound.id(), CustomerPaymentLeg.DEBIT))
                .orElseThrow();
        assertEquals(CustomerPaymentStatus.COMPLETED, outboundRow.status());
        assertEquals("demo-source-ng", outboundRow.customerAccountId());
        assertTrue(platform.customerPayments().find(new CustomerPaymentKey(outbound.id(), CustomerPaymentLeg.CREDIT)).isEmpty());

        var credit = platform.callbacks().onInbound(new RawInboundMessage(
                NgPosInboundAdapter.CODE,
                Market.NG,
                NgPosInboundAdapter.METHOD,
                "demo-proj-in-1",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "demo-va-1",
                Fixtures.stamp(Market.NG),
                Fixtures.CLOCK.instant()
        ));
        var inboundRow = platform.customerPayments()
                .find(new CustomerPaymentKey(credit.id(), CustomerPaymentLeg.CREDIT))
                .orElseThrow();
        assertEquals(CustomerPaymentStatus.COMPLETED, inboundRow.status());

        var book = confirm(platform, "demo-proj-internal", TransferProfile.INTERNAL, "demo-source-ng");
        assertTrue(platform.customerPayments().find(new CustomerPaymentKey(book.id(), CustomerPaymentLeg.DEBIT)).isPresent());
        assertTrue(platform.customerPayments().find(new CustomerPaymentKey(book.id(), CustomerPaymentLeg.CREDIT)).isPresent());
        assertEquals(2, platform.customerPayments().all().stream().filter(row -> row.paymentId().equals(book.id())).count());
    }

    @Test
    void versionGuardDropsALateOrDuplicateUpsert() {
        var nip = new SyncNipProvider("demo-ng-nip-a")
                .scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync-ref"));
        var platform = platform(nip);
        var transfer = confirm(platform, "demo-proj-version", TransferProfile.CUSTOMER, "demo-source-ng");
        var key = new CustomerPaymentKey(transfer.id(), CustomerPaymentLeg.DEBIT);
        var stored = platform.customerPayments().find(key).orElseThrow();

        var stale = platform.customerPayments().upsert(new CustomerPayment(
                stored.paymentId(),
                stored.leg(),
                stored.customerAccountId(),
                stored.source(),
                CustomerPaymentStatus.PROCESSING,
                stored.amount(),
                stored.market(),
                stored.sourceVersion() - 1,
                stored.shardId(),
                stored.createdAt(),
                Instant.parse("2026-12-18T11:00:00Z")
        ));
        assertFalse(stale);
        var duplicate = platform.customerPayments().upsert(stored);
        assertFalse(duplicate);
        assertEquals(CustomerPaymentStatus.COMPLETED, platform.customerPayments().find(key).orElseThrow().status());

        var unknownSnapshot = new CustomerPaymentSnapshot(
                transfer.id(),
                "DEBIT",
                "demo-source-ng",
                "TRANSFER",
                "UNKNOWN",
                transfer.amount(),
                transfer.market(),
                transfer.version() + 1,
                transfer.createdAt(),
                transfer.updatedAt()
        );
        // Direct projector call with a newer version maps UNKNOWN before the write.
        new CustomerPaymentProjector(
                platform.customerPayments(),
                platform.megaMerchants()
        ).project(unknownSnapshot);
        assertEquals(CustomerPaymentStatus.PROCESSING, platform.customerPayments().find(key).orElseThrow().status());
        assertFalse(platform.customerPayments().find(key).orElseThrow().status().name().equals("UNKNOWN"));
    }

    private static PaymentsComposition platform(OutboundProviderPort nip) {
        return PaymentsComposition.builder().account(Market.NG, "0001112223", Fixtures.account("0001112223")).account(Market.NG, "0001112224", Fixtures.account("0001112224"))
                .clock(Fixtures.CLOCK)
                .provider(nip)
                .inboundProvider(new NgPosInboundAdapter())
                .policy(Fixtures.priority(Market.NG, true, Fixtures.candidate(nip.providerCode(), Market.NG, Fixtures.NG_BANK, 0, 10)))
                .account(Market.NG, "demo-va-1", new ResolvedAccount(
                        "demo-va-1",
                        "demo-beneficiary-1",
                        new DestinationPolicy("VIRTUAL_ACCOUNT", "demo-owner", AcceptanceRequirement.NONE, "demo-settle-1")
                ))
                .build();
    }

    private static Transfer confirm(
            PaymentsComposition platform,
            String key,
            TransferProfile profile,
            String source
    ) {
        var intent = platform.api().prepare(new PrepareCommand(
                Market.NG,
                "demo-caller",
                AMOUNT,
                new Destination.NigerianBankAccount(Fixtures.NG_BANK, "0001112223"),
                "API",
                Fixtures.stamp(Market.NG)
        ));
        return platform.api().confirm(new ConfirmCommand(
                intent.id(),
                "demo-caller",
                new IdempotencyKey(key),
                profile,
                source,
                Market.NG
        ));
    }
}
