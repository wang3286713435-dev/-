package com.zhuoyu.delivery.collaboration.audit;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class ProjectAuditCursorCodec {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final byte[] encryptionKey;
    private final byte[] opaqueKey;
    private final String version;
    private final SecureRandom secureRandom;

    @Autowired
    public ProjectAuditCursorCodec(CollaborationMessagingProperties properties) {
        this(properties.getCursorSecret(), properties.getCursorVersion());
    }

    ProjectAuditCursorCodec(String secret, String version) {
        this.encryptionKey = deriveKey(secret, "audit-cursor-encryption");
        this.opaqueKey = deriveKey(secret, "audit-public-identifiers");
        this.version = version == null ? "" : version.trim();
        this.secureRandom = new SecureRandom();
    }

    public String encode(Cursor cursor) {
        requireConfigured();
        Objects.requireNonNull(cursor, "cursor");
        byte[] nonce = new byte[NONCE_BYTES];
        secureRandom.nextBytes(nonce);
        byte[] encrypted = crypt(
            Cipher.ENCRYPT_MODE,
            nonce,
            payload(cursor).getBytes(StandardCharsets.UTF_8)
        );
        return "aud_" + Base64.getUrlEncoder().withoutPadding().encodeToString(
            ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce)
                .put(encrypted)
                .array()
        );
    }

    public Cursor decode(String token, Long expectedProjectId, Long expectedMemberId) {
        requireConfigured();
        try {
            if (token == null || !token.startsWith("aud_")) {
                throw invalid();
            }
            byte[] combined = Base64.getUrlDecoder().decode(token.substring(4));
            if (combined.length <= NONCE_BYTES + TAG_BITS / 8) {
                throw invalid();
            }
            byte[] nonce = new byte[NONCE_BYTES];
            byte[] encrypted = new byte[combined.length - NONCE_BYTES];
            System.arraycopy(combined, 0, nonce, 0, NONCE_BYTES);
            System.arraycopy(combined, NONCE_BYTES, encrypted, 0, encrypted.length);
            String[] fields = new String(
                crypt(Cipher.DECRYPT_MODE, nonce, encrypted),
                StandardCharsets.UTF_8
            ).split("\u0000", -1);
            if (fields.length != 4 || !version.equals(fields[0])) {
                throw invalid();
            }
            Cursor cursor = new Cursor(
                Long.valueOf(fields[1]),
                Long.valueOf(fields[2]),
                Long.parseLong(fields[3])
            );
            if (!Objects.equals(cursor.projectId(), expectedProjectId)
                || !Objects.equals(cursor.memberId(), expectedMemberId)) {
                throw invalid();
            }
            return cursor;
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw invalid();
        }
    }

    byte[] opaqueDigest(String purpose, Long projectId, String value) {
        requireConfigured();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(opaqueKey, "HmacSHA256"));
            mac.update(purpose.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(Long.toString(projectId).getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 is not available", exception);
        }
    }

    private String payload(Cursor cursor) {
        return String.join(
            "\u0000",
            version,
            Long.toString(cursor.projectId()),
            Long.toString(cursor.memberId()),
            Long.toString(cursor.beforeId())
        );
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(
                mode,
                new SecretKeySpec(encryptionKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce)
            );
            return cipher.doFinal(input);
        } catch (GeneralSecurityException exception) {
            if (mode == Cipher.DECRYPT_MODE) {
                throw invalid();
            }
            throw new IllegalStateException("AES-GCM is not available", exception);
        }
    }

    private void requireConfigured() {
        if (encryptionKey.length == 0 || opaqueKey.length == 0 || version.isBlank()) {
            throw new BusinessException(
                "COLLAB_AUDIT_NOT_CONFIGURED",
                "协同审计安全密钥尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static byte[] deriveKey(String secret, String purpose) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            return new byte[0];
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                secret.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"
            ));
            return mac.doFinal(purpose.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 is not available", exception);
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(
            "COLLAB_AUDIT_CURSOR_INVALID",
            "审计游标无效或已不属于当前项目",
            HttpStatus.BAD_REQUEST
        );
    }

    public record Cursor(Long projectId, Long memberId, long beforeId) {
        public Cursor {
            if (projectId == null || projectId <= 0) {
                throw new IllegalArgumentException("projectId must be positive");
            }
            if (memberId == null || memberId <= 0) {
                throw new IllegalArgumentException("memberId must be positive");
            }
            if (beforeId <= 0) {
                throw new IllegalArgumentException("beforeId must be positive");
            }
        }
    }
}
