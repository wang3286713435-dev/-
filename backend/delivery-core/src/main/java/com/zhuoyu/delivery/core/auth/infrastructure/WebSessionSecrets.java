package com.zhuoyu.delivery.core.auth.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

public final class WebSessionSecrets {

    private static final SecureRandom RANDOM = new SecureRandom();

    private WebSessionSecrets() {
    }

    public static String newSessionId() {
        return newRandomId();
    }

    public static String newTokenId() {
        return newRandomId();
    }

    private static String newRandomId() {
        byte[] value = new byte[32];
        RANDOM.nextBytes(value);
        return base64Url(value);
    }

    public static String sha256Base64Url(String value) {
        try {
            return base64Url(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private static String base64Url(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
