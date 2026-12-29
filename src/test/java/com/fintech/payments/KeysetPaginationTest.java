package com.fintech.payments;

import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentLeg;
import com.fintech.payments.projection.CustomerPaymentQuery;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerPaymentStatus;
import com.fintech.payments.projection.MegaMerchantShards;
import com.fintech.payments.projection.PaymentFeedCursor;
import com.fintech.payments.projection.memory.InMemoryCustomerPaymentStore;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins keyset pagination: identical timestamps still have a total order, pages neither
 * duplicate nor skip, and mega-merchant shards fan in.
 */
class KeysetPaginationTest {
    private static final String ACCOUNT = "demo-feed-account";
    private static final Instant T0 = Instant.parse("2026-12-18T12:00:00Z");
    private static final Money AMOUNT = new Money(1_000, Market.NG.currency());

    @Test
    void identicalTimestampsTieBreakWithoutDuplicatesOrSkips() {
        var store = new InMemoryCustomerPaymentStore();
        var shards = new MegaMerchantShards();
        var query = new CustomerPaymentQuery(store, shards);
        var ids = new ArrayList<UUID>();
        for (var index = 0; index < 5; index++) {
            var id = UUID.fromString("00000000-0000-4000-8000-00000000000" + index);
            ids.add(id);
            store.upsert(row(id, ACCOUNT, T0, 0, CustomerPaymentSource.TRANSFER));
        }

        var seen = new ArrayList<UUID>();
        String cursor = null;
        var pages = 0;
        do {
            var page = query.page(ACCOUNT, cursor, 2);
            pages++;
            for (var item : page.items()) {
                seen.add(item.paymentId());
            }
            cursor = page.nextCursor();
            if (!page.hasMore()) {
                break;
            }
        } while (pages < 10);

        assertEquals(5, seen.size());
        assertEquals(5, new HashSet<>(seen).size());
        assertEquals(ids.reversed(), seen);
        assertEquals(3, pages);
    }

    @Test
    void megaMerchantFanInReadsEveryShard() {
        var store = new InMemoryCustomerPaymentStore();
        var shards = new MegaMerchantShards();
        shards.flag(ACCOUNT);
        var query = new CustomerPaymentQuery(store, shards);
        var expected = new HashSet<UUID>();
        for (var index = 0; index < 32; index++) {
            var id = new UUID(0x4000L, index + 1L);
            expected.add(id);
            store.upsert(row(id, ACCOUNT, T0.minusSeconds(index), shards.shardFor(ACCOUNT, id), CustomerPaymentSource.TRANSFER));
        }
        var seen = new HashSet<UUID>();
        String cursor = null;
        while (true) {
            var page = query.page(ACCOUNT, cursor, 7);
            page.items().forEach(item -> seen.add(item.paymentId()));
            if (!page.hasMore()) {
                break;
            }
            cursor = page.nextCursor();
            PaymentFeedCursor.decode(cursor);
        }
        assertEquals(expected, seen);
        assertTrue(store.all().stream().map(CustomerPayment::shardId).distinct().count() > 1);
    }

    private static CustomerPayment row(
            UUID paymentId,
            String account,
            Instant createdAt,
            int shardId,
            CustomerPaymentSource source
    ) {
        return new CustomerPayment(
                paymentId,
                source == CustomerPaymentSource.INCOMING_CREDIT ? CustomerPaymentLeg.CREDIT : CustomerPaymentLeg.DEBIT,
                account,
                source,
                CustomerPaymentStatus.COMPLETED,
                AMOUNT,
                Market.NG,
                1,
                shardId,
                createdAt,
                createdAt
        );
    }
}
