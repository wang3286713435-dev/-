package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionCursorCodec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

@Component
public class SecureBimLwV2ViewerTokens implements BimLwV2ViewerTokens {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final ComponentProjectionCursorCodec componentCursors;

    public SecureBimLwV2ViewerTokens() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        componentCursors = new ComponentProjectionCursorCodec(secret);
    }

    @Override
    public String newLaunchCode() {
        return "bimlaunch_" + opaqueToken();
    }

    @Override
    public String newSessionHandle() {
        return "bimsession_" + opaqueToken();
    }

    @Override
    public String newComponentCursor(
        long lastRowId,
        String artifactSetDigest,
        String sessionHandleHash,
        String queryFingerprint
    ) {
        return componentCursors.encode(
            lastRowId,
            artifactSetDigest,
            sessionHandleHash,
            queryFingerprint
        );
    }

    @Override
    public String newReadyModelCursor(long lastModelId, long projectId) {
        return componentCursors.encode(
            lastModelId,
            "ready-model-catalog",
            "project:" + projectId,
            "v1"
        ).replaceFirst("^bimcompcur_", "bimreadycur_");
    }

    @Override
    public long readyModelCursorPosition(String cursor, long projectId) {
        if (cursor == null || !cursor.startsWith("bimreadycur_")) {
            throw new IllegalArgumentException("invalid ready-model cursor");
        }
        return componentCursors.decode(
            cursor.replaceFirst("^bimreadycur_", "bimcompcur_"),
            "ready-model-catalog",
            "project:" + projectId,
            "v1"
        );
    }

    @Override
    public long componentCursorPosition(
        String cursor,
        String artifactSetDigest,
        String sessionHandleHash,
        String queryFingerprint
    ) {
        return componentCursors.decode(
            cursor,
            artifactSetDigest,
            sessionHandleHash,
            queryFingerprint
        );
    }

    @Override
    public String digest(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String opaqueToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
