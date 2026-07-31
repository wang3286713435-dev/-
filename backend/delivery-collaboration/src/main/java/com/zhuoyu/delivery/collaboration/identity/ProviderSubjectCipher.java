package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class ProviderSubjectCipher {

    private static final short VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final CollaborationMessagingNotificationProperties properties;
    private final SecureRandom random = new SecureRandom();

    public ProviderSubjectCipher(CollaborationMessagingNotificationProperties properties) {
        this.properties = properties;
    }

    public boolean isConfigured() {
        return properties.getSubjectEncryptionKey() != null
            && !properties.getSubjectEncryptionKey().isBlank();
    }

    public EncryptedSubject encrypt(String subject) {
        if (!isConfigured() || subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("Provider subject encryption is not configured");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            byte[] encrypted = cipher.doFinal(subject.getBytes(StandardCharsets.UTF_8));
            return new EncryptedSubject(
                ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array(),
                VERSION
            );
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Provider subject encryption failed");
        }
    }

    public String decrypt(byte[] ciphertext, short version) {
        if (!isConfigured()
            || version != VERSION
            || ciphertext == null
            || ciphertext.length <= NONCE_BYTES) {
            throw new IllegalArgumentException("Provider subject ciphertext is invalid");
        }
        byte[] nonce = Arrays.copyOfRange(ciphertext, 0, NONCE_BYTES);
        byte[] encrypted = Arrays.copyOfRange(ciphertext, NONCE_BYTES, ciphertext.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException exception) {
            throw new IllegalArgumentException("Provider subject ciphertext is invalid");
        }
    }

    private SecretKeySpec key() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                properties.getSubjectEncryptionKey().getBytes(StandardCharsets.UTF_8)
            );
            return new SecretKeySpec(digest, "AES");
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Provider subject key derivation failed");
        }
    }

    public record EncryptedSubject(byte[] ciphertext, short version) {
        public EncryptedSubject {
            ciphertext = ciphertext == null ? null : ciphertext.clone();
        }

        @Override
        public byte[] ciphertext() {
            return ciphertext == null ? null : ciphertext.clone();
        }
    }
}
