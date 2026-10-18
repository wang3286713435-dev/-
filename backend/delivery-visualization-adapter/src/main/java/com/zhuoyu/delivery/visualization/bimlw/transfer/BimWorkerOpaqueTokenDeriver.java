package com.zhuoyu.delivery.visualization.bimlw.transfer;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Derives restart-stable opaque handles without persisting raw credentials.
 * The key is copied on construction and is never exposed or rendered.
 */
public final class BimWorkerOpaqueTokenDeriver {

    private static final String HMAC = "HmacSHA256";
    private final byte[] key;

    public BimWorkerOpaqueTokenDeriver(byte[] key) {
        byte[] safe = Arrays.copyOf(
            Objects.requireNonNull(key, "key"),
            key.length
        );
        if (safe.length < 32) {
            throw new IllegalArgumentException(
                "remote worker token key must contain at least 32 bytes"
            );
        }
        this.key = safe;
    }

    public String derive(String prefix, String purpose, String identity) {
        requireText(prefix, "prefix");
        requireText(purpose, "purpose");
        requireIdentity(identity);
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            byte[] digest = mac.doFinal(
                ("BIM_WORKER_REMOTE_V1\u0000"
                    + purpose
                    + "\u0000"
                    + identity).getBytes(StandardCharsets.UTF_8)
            );
            return prefix + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(HMAC + " is unavailable", impossible);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null
            || value.isBlank()
            || value.length() > 512
            || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " is invalid");
        }
    }

    /**
     * The identity is an internal canonical tuple, not a caller-visible token.
     * Existing transfer identities deliberately use NUL and newline separators
     * so fields cannot be concatenated ambiguously. Keep the public prefix and
     * purpose strict while allowing those canonical separators here.
     */
    private static void requireIdentity(String value) {
        if (value == null || value.isBlank() || value.length() > 4096) {
            throw new IllegalArgumentException("identity is invalid");
        }
    }

    @Override
    public String toString() {
        return "BimWorkerOpaqueTokenDeriver[key=<redacted>]";
    }
}
