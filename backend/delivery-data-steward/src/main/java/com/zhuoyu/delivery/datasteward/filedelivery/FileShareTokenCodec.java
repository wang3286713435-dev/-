package com.zhuoyu.delivery.datasteward.filedelivery;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class FileShareTokenCodec {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final byte[] secret;
    private final SecureRandom random;

    FileShareTokenCodec(String secret, SecureRandom random) {
        String value = Objects.requireNonNull(secret, "secret").trim();
        if (value.length() < 32) {
            throw new IllegalArgumentException("file share secret must contain at least 32 characters");
        }
        this.secret = value.getBytes(StandardCharsets.UTF_8);
        this.random = Objects.requireNonNull(random, "random");
    }

    String randomToken() {
        byte[] value = new byte[32];
        random.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    String randomExtractCode() {
        return "%06d".formatted(random.nextInt(1_000_000));
    }

    String digest(String purpose, String value) {
        return HexFormat.of().formatHex(hmac(purpose, value));
    }

    String deriveToken(String purpose, String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(purpose, value));
    }

    private byte[] hmac(String purpose, String value) {
        if (purpose == null || purpose.isBlank() || value == null || value.isBlank()) {
            throw new IllegalArgumentException("digest purpose and value are required");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            mac.update(purpose.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

    boolean matches(String purpose, String value, String expectedDigest) {
        if (expectedDigest == null || expectedDigest.length() != 64) {
            return false;
        }
        return MessageDigest.isEqual(
            digest(purpose, value).getBytes(StandardCharsets.US_ASCII),
            expectedDigest.getBytes(StandardCharsets.US_ASCII)
        );
    }
}
