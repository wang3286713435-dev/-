package com.zhuoyu.delivery.datasteward.filedelivery;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class FileShareExtractCodeCipher {

    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String activeKeyVersion;
    private final Map<String, SecretKeySpec> keys;
    private final SecureRandom random;

    FileShareExtractCodeCipher(
        String activeKeyVersion,
        Map<String, String> configuredKeys,
        SecureRandom random
    ) {
        this.activeKeyVersion = requireKeyVersion(activeKeyVersion);
        this.keys = deriveKeys(configuredKeys);
        if (!keys.containsKey(this.activeKeyVersion)) {
            throw new IllegalArgumentException("active extract-code key version is unavailable");
        }
        this.random = Objects.requireNonNull(random, "random");
    }

    Envelope seal(String extractCode, String binding) {
        String value = requireExtractCode(extractCode);
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(
                Cipher.ENCRYPT_MODE,
                keys.get(activeKeyVersion),
                new GCMParameterSpec(TAG_BITS, nonce)
            );
            cipher.updateAAD(requireBinding(binding));
            byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return new Envelope(
                encode(ciphertext), encode(nonce), activeKeyVersion
            );
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("extract-code encryption is unavailable", exception);
        }
    }

    String open(Envelope envelope, String binding) {
        try {
            Envelope value = Objects.requireNonNull(envelope, "envelope");
            SecretKeySpec key = keys.get(requireKeyVersion(value.keyVersion()));
            if (key == null) {
                throw new IllegalArgumentException("extract-code key version is unavailable");
            }
            byte[] nonce = decode(value.nonce());
            if (nonce.length != NONCE_BYTES) {
                throw new IllegalArgumentException("extract-code nonce is invalid");
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(requireBinding(binding));
            return requireExtractCode(new String(
                cipher.doFinal(decode(value.ciphertext())), StandardCharsets.UTF_8
            ));
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new IllegalArgumentException("extract-code envelope is invalid", exception);
        }
    }

    private static Map<String, SecretKeySpec> deriveKeys(Map<String, String> configuredKeys) {
        if (configuredKeys == null || configuredKeys.isEmpty()) {
            throw new IllegalArgumentException("extract-code encryption keys are unavailable");
        }
        Map<String, SecretKeySpec> derived = new LinkedHashMap<>();
        configuredKeys.forEach((version, secret) -> derived.put(
            requireKeyVersion(version),
            new SecretKeySpec(deriveKey(requireSecret(secret)), "AES")
        ));
        return Map.copyOf(derived);
    }

    private static byte[] deriveKey(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("file-share-extract-code-v1".getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return digest.digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String requireExtractCode(String value) {
        if (value == null || !value.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("extract code is invalid");
        }
        return value;
    }

    private static String requireKeyVersion(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._-]{1,32}")) {
            throw new IllegalArgumentException("extract-code key version is invalid");
        }
        return value;
    }

    private static String requireSecret(String value) {
        if (value == null || value.trim().length() < 32) {
            throw new IllegalArgumentException("extract-code key must contain at least 32 characters");
        }
        return value.trim();
    }

    private static byte[] requireBinding(String value) {
        if (value == null || value.isBlank() || value.length() > 512) {
            throw new IllegalArgumentException("extract-code binding is invalid");
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static byte[] decode(String value) {
        return Base64.getUrlDecoder().decode(Objects.requireNonNull(value, "encoded value"));
    }

    record Envelope(String ciphertext, String nonce, String keyVersion) {
    }
}
