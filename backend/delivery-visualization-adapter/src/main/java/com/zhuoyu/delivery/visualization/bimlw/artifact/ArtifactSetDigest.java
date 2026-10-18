package com.zhuoyu.delivery.visualization.bimlw.artifact;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Derives an immutable, out-of-band identity for one verified BIM artifact set.
 *
 * <p>The digest deliberately binds the independently verified manifest evidence
 * and every verified slot. Length-prefixing prevents two different field
 * boundaries from producing the same byte stream.</p>
 */
public final class ArtifactSetDigest {

    private static final byte[] DOMAIN =
        "ZHUOYU_BIM_ARTIFACT_SET_SHA256_V1\0"
            .getBytes(StandardCharsets.UTF_8);

    private ArtifactSetDigest() {
    }

    public static String sha256(VerifiedBimArtifactPackage artifactPackage) {
        Objects.requireNonNull(artifactPackage, "artifactPackage");
        MessageDigest digest = newSha256();
        digest.update(DOMAIN);

        VerifiedBimArtifactPackage.VerifiedManifest manifest =
            Objects.requireNonNull(artifactPackage.manifest(), "manifest");
        putString(digest, manifest.checksum());
        putLong(digest, manifest.sizeBytes());

        artifactPackage.artifacts().stream()
            .sorted(Comparator.comparing(artifact -> artifact.slot().name()))
            .forEach(artifact -> {
                putString(digest, artifact.slot().name());
                putString(digest, artifact.relativePath());
                putString(digest, artifact.mimeType());
                putString(digest, artifact.checksum());
                putLong(digest, artifact.sizeBytes());
            });

        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void putString(MessageDigest digest, String value) {
        byte[] bytes = Objects.requireNonNull(value, "digest field")
            .getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static void putLong(MessageDigest digest, long value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }
}
