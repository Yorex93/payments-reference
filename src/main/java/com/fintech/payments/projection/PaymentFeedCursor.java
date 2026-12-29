package com.fintech.payments.projection;

import java.util.Comparator;
import com.fintech.payments.shared.RefusedRequestException;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset cursor for the customer feed.
 *
 * <p>The payload is {@code (created_at, payment_id, source)} plus {@code leg}, because
 * an internal book transfer shares {@code payment_id} across two legs. The encoded form
 * is URL-safe base64 so a client can pass it back without seeing the fields. There is
 * no offset: a page continues strictly after this tuple.
 */
public record PaymentFeedCursor(
        Instant createdAt,
        UUID paymentId,
        CustomerPaymentSource source,
        CustomerPaymentLeg leg
) {
    public PaymentFeedCursor {
        if (createdAt == null || paymentId == null || source == null || leg == null) {
            throw new IllegalArgumentException("cursor tuple is incomplete");
        }
    }

    public static PaymentFeedCursor from(CustomerPayment payment) {
        return new PaymentFeedCursor(payment.createdAt(), payment.paymentId(), payment.source(), payment.leg());
    }

    public String encode() {
        var payload = createdAt + "|" + paymentId + "|" + source.name() + "|" + leg.name();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    /** Clients should pass back what they were given, but nothing stops them from sending something else. */
    public static PaymentFeedCursor decode(String cursor) {
        try {
            var parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 4) {
                throw new RefusedRequestException("cursor is not one of ours");
            }
            return new PaymentFeedCursor(
                    Instant.parse(parts[0]),
                    UUID.fromString(parts[1]),
                    CustomerPaymentSource.valueOf(parts[2]),
                    CustomerPaymentLeg.valueOf(parts[3])
            );
        } catch (IllegalArgumentException | DateTimeException unreadable) {
            throw new RefusedRequestException("cursor is not one of ours", unreadable);
        }
    }

    /**
     * Compares ids as text, as the database does. {@code UUID.compareTo} orders them differently,
     * and a page boundary would then skip or repeat rows.
     */
    public static final Comparator<CustomerPayment> NEWEST_FIRST = Comparator
            .comparing(CustomerPayment::createdAt)
            .thenComparing(payment -> payment.paymentId().toString())
            .thenComparing(payment -> payment.source().name())
            .thenComparing(payment -> payment.leg().name())
            .reversed();

    /**
     * Newest-first total order: created_at DESC, payment_id DESC, source DESC, leg DESC.
     * A row is after this cursor when it compares strictly later in that order.
     */
    public boolean precedes(CustomerPayment payment) {
        var byTime = payment.createdAt().compareTo(createdAt);
        if (byTime != 0) {
            return byTime < 0;
        }
        var byId = payment.paymentId().toString().compareTo(paymentId.toString());
        if (byId != 0) {
            return byId < 0;
        }
        var bySource = payment.source().name().compareTo(source.name());
        if (bySource != 0) {
            return bySource < 0;
        }
        return payment.leg().name().compareTo(leg.name()) < 0;
    }
}
