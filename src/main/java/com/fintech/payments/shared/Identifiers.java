package com.fintech.payments.shared;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;

/**
 * Display and correlation helpers for account identifiers. Masking keeps the tail for
 * support and drops the rest. The fingerprint is a short SHA-256 prefix over market,
 * institution, and identifier so logs can correlate a destination without storing the
 * raw number. It is not an authentication secret.
 */
public final class Identifiers {
    private Identifiers() {
    }

    public static String mask(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return "****";
        }
        var trimmed = identifier.strip();
        if (trimmed.length() <= 4) {
            return "****";
        }
        return "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String fingerprint(Market market, InstitutionId institutionId, String identifier) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var payload = market.name() + "|" + institutionId.value() + "|" + identifier;
            var hash = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** Two digits of every IBAN make it 1 modulo 97, so one wrong or swapped digit shows. */
    static boolean ibanChecksumFits(String iban) {
        var digits = (iban.substring(4) + iban.substring(0, 4)).chars()
                .mapToObj(character -> Integer.toString(Character.digit(character, 36))).collect(Collectors.joining());
        return new BigInteger(digits).mod(BigInteger.valueOf(97)).intValue() == 1;
    }
}
