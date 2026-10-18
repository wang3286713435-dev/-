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
 * Frozen V3 digest policy that binds one artifact set to an exact immutable
 * MinIO storage object and physical version. V2 remains byte-for-byte stable.
 */
public final class BimArtifactDigestV3 {

    private static final String PAYLOAD_DOMAIN =
        "ZHUOYU_BIM_LW_PAYLOAD_SET_V3";
    private static final String BINDING_DOMAIN =
        "ZHUOYU_BIM_LW_BINDING_MANIFEST_V3";
    private static final String ARTIFACT_SET_DOMAIN =
        "ZHUOYU_BIM_LW_ARTIFACT_SET_V3";

    private BimArtifactDigestV3() {
    }

    public static Digests compute(BimArtifactManifestV2 manifest) {
        BimArtifactManifestV2 safe = requireV3(manifest);
        String payloadSetDigest = sha256(payloadSetBytes(safe));
        String bindingManifestDigest = sha256(
            bindingManifestBytes(safe, payloadSetDigest)
        );
        String artifactSetDigest = sha256(
            artifactSetBytes(
                safe.manifestSchemaVersion(),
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
        BimArtifactManifestV2 safe = requireV3(manifest);
        Digests expected = compute(safe);
        requireEqual(
            "payloadSetDigest",
            expected.payloadSetDigest(),
            safe.payloadSetDigest()
        );
        requireEqual(
            "bindingManifestDigest",
            expected.bindingManifestDigest(),
            safe.bindingManifestDigest()
        );
        requireEqual(
            "artifactSetDigest",
            expected.artifactSetDigest(),
            safe.artifactSetDigest()
        );
        return expected;
    }

    private static BimArtifactManifestV2 requireV3(
        BimArtifactManifestV2 manifest
    ) {
        BimArtifactManifestV2 safe = Objects.requireNonNull(
            manifest,
            "manifest"
        );
        if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
            safe.manifestSchemaVersion()
        )) {
            throw new IllegalArgumentException(
                "BimArtifactDigestV3 requires bim-lw-artifact-set/3"
            );
        }
        if (!safe.source().hasExactPhysicalBinding()) {
            throw new IllegalArgumentException(
                "BimArtifactDigestV3 requires exact physical source binding"
            );
        }
        return safe;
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
            putText(output, source.storageObjectId());
            putText(output, source.physicalObjectVersionId());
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
                "in-memory BIM V3 digest encoding failed",
                impossible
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
