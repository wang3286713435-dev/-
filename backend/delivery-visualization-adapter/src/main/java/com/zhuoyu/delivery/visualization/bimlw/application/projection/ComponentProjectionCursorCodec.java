package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Authenticated opaque cursor bound to one artifact, projection and query. */
public final class ComponentProjectionCursorCodec {
    private static final String PREFIX = "bimcompcur_";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder()
        .withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;

    public ComponentProjectionCursorCodec(byte[] secret) {
        Objects.requireNonNull(secret, "secret");
        if (secret.length < 32) {
            throw new IllegalArgumentException(
                "cursor secret must contain at least 32 bytes"
            );
        }
        this.secret = Arrays.copyOf(secret, secret.length);
    }

    public String encode(
        long offset,
        String artifactSetDigest,
        String projectionVersion,
        String queryFingerprint
    ) {
        if (offset < 0L) throw invalid();
        String payload = String.join(
            "\n",
            "1",
            Long.toString(offset),
            artifactSetDigest,
            ENCODER.encodeToString(
                projectionVersion.getBytes(StandardCharsets.UTF_8)
            ),
            queryFingerprint
        );
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        byte[] signature = sign(bytes);
        byte[] envelope = Arrays.copyOf(bytes, bytes.length + signature.length);
        System.arraycopy(
            signature,
            0,
            envelope,
            bytes.length,
            signature.length
        );
        return PREFIX + ENCODER.encodeToString(envelope);
    }

    public long decode(
        String cursor,
        String expectedArtifactSetDigest,
        String expectedProjectionVersion,
        String expectedQueryFingerprint
    ) {
        try {
            if (cursor == null || !cursor.startsWith(PREFIX)) throw invalid();
            String encodedEnvelope = cursor.substring(PREFIX.length());
            byte[] envelope = DECODER.decode(encodedEnvelope);
            if (!ENCODER.encodeToString(envelope).equals(encodedEnvelope)) {
                throw invalid();
            }
            if (envelope.length <= 32) throw invalid();
            byte[] payloadBytes = Arrays.copyOf(
                envelope,
                envelope.length - 32
            );
            byte[] signature = Arrays.copyOfRange(
                envelope,
                envelope.length - 32,
                envelope.length
            );
            if (!MessageDigest.isEqual(sign(payloadBytes), signature)) {
                throw invalid();
            }
            String[] payload = new String(
                payloadBytes,
                StandardCharsets.UTF_8
            ).split("\n", -1);
            if (payload.length != 5 || !"1".equals(payload[0])) throw invalid();
            long offset = Long.parseLong(payload[1]);
            String projectionVersion = new String(
                DECODER.decode(payload[3]),
                StandardCharsets.UTF_8
            );
            if (
                offset < 0L
                    || !expectedArtifactSetDigest.equals(payload[2])
                    || !expectedProjectionVersion.equals(projectionVersion)
                    || !expectedQueryFingerprint.equals(payload[4])
            ) {
                throw invalid();
            }
            return offset;
        } catch (ComponentProjectionCursorException known) {
            throw known;
        } catch (Exception ignored) {
            throw invalid();
        }
    }

    private byte[] sign(byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload);
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ComponentProjectionCursorException invalid() {
        return new ComponentProjectionCursorException();
    }
}
