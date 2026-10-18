package com.zhuoyu.delivery.shared.contract.bimlw;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Frozen cross-language digest policy for one BIM artifact-set V2 manifest.
 *
 * <p>Every scalar uses a deterministic binary encoding: UTF-8 strings are
 * prefixed by an unsigned-compatible four-byte big-endian length, integers are
 * eight-byte big-endian values, and booleans are one byte. Each digest starts
 * with a distinct domain string so bytes from one digest cannot be replayed as
 * another digest. {@code payloadSetDigest} deliberately excludes opaque
 * artifact references and business binding, so it is a content identity only;
 * it must never be used as a reuse authorization key without project and
 * security-domain scope.</p>
 */
public final class BimArtifactDigestV2 {

    private static final String PAYLOAD_DOMAIN =
        "ZHUOYU_BIM_LW_PAYLOAD_SET_V2";
    private static final String BINDING_DOMAIN =
        "ZHUOYU_BIM_LW_BINDING_MANIFEST_V2";
    private static final String ARTIFACT_SET_DOMAIN =
        "ZHUOYU_BIM_LW_ARTIFACT_SET_V2";

    private BimArtifactDigestV2() {
    }

    public static Digests compute(BimArtifactManifestV2 manifest) {
        Objects.requireNonNull(manifest, "manifest");
        requireV2(manifest);
        String payloadSetDigest = sha256(payloadSetBytes(manifest));
        String bindingManifestDigest = sha256(
            bindingManifestBytes(manifest, payloadSetDigest)
        );
        String artifactSetDigest = sha256(
            artifactSetBytes(
                manifest.manifestSchemaVersion(),
                payloadSetDigest,
                bindingManifestDigest
            )
        );
        return new Digests(
            payloadSetDigest,
            bindingManifestDigest,
            artifactSetDigest
        );
    }

    public static Digests verify(BimArtifactManifestV2 manifest) {
        requireV2(Objects.requireNonNull(manifest, "manifest"));
        Digests expected = compute(manifest);
        requireEqual(
            "payloadSetDigest",
            expected.payloadSetDigest(),
            manifest.payloadSetDigest()
        );
        requireEqual(
            "bindingManifestDigest",
            expected.bindingManifestDigest(),
            manifest.bindingManifestDigest()
        );
        requireEqual(
            "artifactSetDigest",
            expected.artifactSetDigest(),
            manifest.artifactSetDigest()
        );
        return expected;
    }

    private static byte[] payloadSetBytes(BimArtifactManifestV2 manifest) {
        return encoded(PAYLOAD_DOMAIN, output -> {
            putText(output, manifest.manifestSchemaVersion());
            output.writeInt(manifest.payloads().size());
            for (BimArtifactManifestV2.Payload payload : manifest.payloads()) {
                putText(output, payload.slot().name());
                putText(output, payload.checksum());
                output.writeLong(payload.sizeBytes());
                putText(output, payload.mimeType());
                output.writeBoolean(payload.bindingNeutral());
            }
        });
    }

    private static byte[] bindingManifestBytes(
        BimArtifactManifestV2 manifest,
        String payloadSetDigest
    ) {
        return encoded(BINDING_DOMAIN, output -> {
            putText(output, manifest.manifestSchemaVersion());
            BimArtifactManifestV2.Binding binding = manifest.binding();
            putText(output, binding.projectId());
            putText(output, binding.modelId());
            putText(output, binding.canonicalAssetUuid());
            putText(output, binding.fileId());
            putText(output, binding.revisionId());

            BimArtifactManifestV2.Source source = manifest.source();
            putText(output, source.sourceObjectVersionId());
            putText(output, source.checksum());
            output.writeLong(source.sizeBytes());

            BimArtifactManifestV2.Converter converter = manifest.converter();
            putText(output, converter.name());
            putText(output, converter.version());
            putText(output, converter.workerBuildId());
            putText(output, manifest.configHash());
            putText(output, payloadSetDigest);

            output.writeInt(manifest.payloads().size());
            for (BimArtifactManifestV2.Payload payload : manifest.payloads()) {
                putText(output, payload.slot().name());
                putText(output, payload.artifactRef());
                putText(output, payload.checksum());
                output.writeLong(payload.sizeBytes());
                putText(output, payload.mimeType());
                output.writeBoolean(payload.bindingNeutral());
            }
        });
    }

    private static byte[] artifactSetBytes(
        String schemaVersion,
        String payloadSetDigest,
        String bindingManifestDigest
    ) {
        return encoded(ARTIFACT_SET_DOMAIN, output -> {
            putText(output, schemaVersion);
            putText(output, payloadSetDigest);
            putText(output, bindingManifestDigest);
        });
    }

    private static byte[] encoded(String domain, Encoder encoder) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                putText(output, domain);
                encoder.encode(output);
            }
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(
                "in-memory BIM digest encoding failed",
                impossible
            );
        }
    }

    private static void requireV2(BimArtifactManifestV2 manifest) {
        if (!BimArtifactManifestV2.SCHEMA_VERSION.equals(
            manifest.manifestSchemaVersion()
        )) {
            throw new IllegalArgumentException(
                "BimArtifactDigestV2 requires bim-lw-artifact-set/2"
            );
        }
    }

    private static void putText(DataOutputStream output, String value)
        throws IOException {
        byte[] bytes = Objects.requireNonNull(value, "digest field")
            .getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void requireEqual(
        String fieldName,
        String expected,
        String actual
    ) {
        if (!MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.US_ASCII),
            actual.getBytes(StandardCharsets.US_ASCII)
        )) {
            throw new IllegalArgumentException(fieldName + " does not match");
        }
    }

    @FunctionalInterface
    private interface Encoder {
        void encode(DataOutputStream output) throws IOException;
    }

    public record Digests(
        String payloadSetDigest,
        String bindingManifestDigest,
        String artifactSetDigest
    ) {
    }
}
