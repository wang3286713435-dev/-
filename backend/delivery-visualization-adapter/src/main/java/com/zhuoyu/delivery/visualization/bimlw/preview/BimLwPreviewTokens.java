package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BimLwPreviewTokens {

    private final SecureRandom random = new SecureRandom();
    private final byte[] tokenKey;

    @Autowired
    public BimLwPreviewTokens(
        @Value("${delivery.bim-lw.public-viewer.token-key:}") String encodedKey
    ) {
        tokenKey = encodedKey == null || encodedKey.isBlank()
            ? new byte[0]
            : Base64.getDecoder().decode(encodedKey.trim());
    }

    BimLwPreviewTokens(byte[] tokenKey) {
        this.tokenKey = tokenKey.clone();
    }

    public void requireReady() {
        if (tokenKey.length != 32) {
            throw new IllegalStateException(
                "delivery.bim-lw.public-viewer.token-key must decode to 32 bytes"
            );
        }
    }

    public String newNonce() {
        byte[] value = new byte[16];
        random.nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    public String shareToken(
        String shareHandle,
        BimLwPreviewShareStore.FixedReadyTarget target
    ) {
        requireReady();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(
            "share:" + shareHandle + ":" + target.projectId() + ":" + target.modelId()
                + ":" + target.revisionId() + ":" + target.artifactSetDigest()
        ));
    }

    public String newSessionToken() {
        byte[] value = new byte[32];
        random.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    public String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public String opaqueHandle(String prefix) {
        return prefix + digest(newSessionToken());
    }

    public String resourceHandle(String artifactSetDigest, String artifactCode) {
        return "bimres_" + digest(artifactSetDigest + ":" + artifactCode);
    }

    public String componentCursor(
        long rowId,
        long artifactSetId,
        String parent,
        String search
    ) {
        String payload = rowId + ":" + artifactSetId + ":"
            + (parent == null ? "" : parent) + ":" + search;
        byte[] mac = hmac("cursor:" + payload);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            (payload + ":" + HexFormat.of().formatHex(mac)).getBytes(StandardCharsets.UTF_8)
        );
    }

    public long readComponentCursor(
        String cursor,
        long artifactSetId,
        String parent,
        String search
    ) {
        if (cursor == null || cursor.isBlank()) {
            return 0L;
        }
        try {
            String decoded = new String(
                Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8
            );
            int separator = decoded.lastIndexOf(':');
            String payload = decoded.substring(0, separator);
            String supplied = decoded.substring(separator + 1);
            String expected = HexFormat.of().formatHex(hmac("cursor:" + payload));
            if (!MessageDigest.isEqual(
                supplied.getBytes(StandardCharsets.US_ASCII),
                expected.getBytes(StandardCharsets.US_ASCII)
            )) {
                throw new IllegalArgumentException("invalid cursor");
            }
            String suffix = ":" + artifactSetId + ":"
                + (parent == null ? "" : parent) + ":" + search;
            if (!payload.endsWith(suffix)) {
                throw new IllegalArgumentException("cursor scope changed");
            }
            return Long.parseLong(payload.substring(0, payload.indexOf(':')));
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("invalid component cursor", exception);
        }
    }

    private byte[] hmac(String value) {
        requireReady();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(tokenKey, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("HMAC unavailable", exception);
        }
    }
}
