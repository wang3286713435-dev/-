package com.zhuoyu.delivery.datasteward.filedelivery;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class FileShareDownloadUrlCipher {

    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random;

    FileShareDownloadUrlCipher(String secret, SecureRandom random) {
        String value = Objects.requireNonNull(secret, "secret").trim();
        if (value.length() < 32) {
            throw new IllegalArgumentException("file share secret must contain at least 32 characters");
        }
        this.key = new SecretKeySpec(deriveKey(value), "AES");
        this.random = Objects.requireNonNull(random, "random");
    }

    String seal(URI signedUrl, String binding) {
        URI value = requireHttps(signedUrl);
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(requireBinding(binding));
            byte[] ciphertext = cipher.doFinal(value.toASCIIString().getBytes(StandardCharsets.UTF_8));
            ByteBuffer envelope = ByteBuffer.allocate(1 + nonce.length + ciphertext.length);
            envelope.put((byte) VERSION).put(nonce).put(ciphertext);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(envelope.array());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("download URL encryption is unavailable", exception);
        }
    }

    URI open(String envelope, String binding) {
        try {
            byte[] encoded = Base64.getUrlDecoder().decode(
                Objects.requireNonNull(envelope, "envelope")
            );
            if (encoded.length <= 1 + NONCE_BYTES + 16) {
                throw new IllegalArgumentException("download URL envelope is invalid");
            }
            ByteBuffer buffer = ByteBuffer.wrap(encoded);
            if (Byte.toUnsignedInt(buffer.get()) != VERSION) {
                throw new IllegalArgumentException("download URL envelope version is invalid");
            }
            byte[] nonce = new byte[NONCE_BYTES];
            buffer.get(nonce);
            byte[] ciphertext = new byte[buffer.remaining()];
            buffer.get(ciphertext);
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(requireBinding(binding));
            URI value = URI.create(new String(
                cipher.doFinal(ciphertext), StandardCharsets.UTF_8
            ));
            return requireHttps(value);
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new IllegalArgumentException("download URL envelope is invalid", exception);
        }
    }

    private static byte[] deriveKey(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("file-share-download-url-v1".getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return digest.digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static byte[] requireBinding(String binding) {
        if (binding == null || binding.isBlank() || binding.length() > 512) {
            throw new IllegalArgumentException("download URL binding is invalid");
        }
        return binding.getBytes(StandardCharsets.UTF_8);
    }

    private static URI requireHttps(URI value) {
        if (value == null || !"https".equalsIgnoreCase(value.getScheme())
            || value.getHost() == null || value.getHost().isBlank()) {
            throw new IllegalArgumentException("signed download URL must use HTTPS");
        }
        return value;
    }
}
