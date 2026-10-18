package com.zhuoyu.delivery.visualization.bimlw.port;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Joins the bound V2 manifest with the exact evidence returned by the deep
 * semantic validator. A caller cannot obtain a seal command through this gate
 * without supplying evidence for the same immutable eight payloads and
 * component projection.
 */
public final class BimLwV2PublicationEvidenceGate {

    public ValidatedManifest accept(
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound,
        BimArtifactSemanticValidator.ValidationResult semantic
    ) {
        if (bound == null) {
            throw new IllegalArgumentException("bound V2 manifest is required");
        }
        if (semantic == null) {
            throw new IllegalArgumentException(
                "semantic validation evidence is required"
            );
        }
        BimArtifactManifestV2 manifest = bound.manifest();
        BimArtifactDigestV3.Digests verified = BimArtifactDigestV3.verify(
            manifest
        );
        if (
            !verified.equals(bound.digests())
                || !manifest.artifactSetDigest().equals(
                    semantic.artifactSetDigest()
                )
        ) {
            throw mismatch(
                "semantic validation evidence does not match bound manifest"
            );
        }
        verifyPayloadEvidence(manifest, semantic.payloads());
        verifyProjectionEvidence(manifest, semantic);
        return new ValidatedManifest(bound, semantic);
    }

    private static void verifyPayloadEvidence(
        BimArtifactManifestV2 manifest,
        Map<BimArtifactPayloadSlot,
            BimArtifactSemanticValidator.PayloadEvidence> semanticPayloads
    ) {
        if (semanticPayloads == null) {
            throw mismatch(
                "semantic payload evidence does not match bound manifest"
            );
        }
        EnumMap<BimArtifactPayloadSlot, BimArtifactManifestV2.Payload> expected =
            new EnumMap<>(BimArtifactPayloadSlot.class);
        manifest.payloads().forEach(payload -> expected.put(
            payload.slot(),
            payload
        ));
        if (!semanticPayloads.keySet().equals(expected.keySet())) {
            throw mismatch(
                "semantic payload evidence does not match bound manifest"
            );
        }
        for (Map.Entry<BimArtifactPayloadSlot, BimArtifactManifestV2.Payload>
            entry : expected.entrySet()) {
            BimArtifactSemanticValidator.PayloadEvidence evidence =
                semanticPayloads.get(entry.getKey());
            BimArtifactManifestV2.Payload payload = entry.getValue();
            if (
                evidence == null
                    || !payload.checksum().equals(evidence.checksum())
                    || payload.sizeBytes() != evidence.sizeBytes()
                    || !payload.mimeType().equals(evidence.mimeType())
            ) {
                throw mismatch(
                    "semantic payload evidence does not match bound manifest"
                );
            }
        }
    }

    private static void verifyProjectionEvidence(
        BimArtifactManifestV2 manifest,
        BimArtifactSemanticValidator.ValidationResult semantic
    ) {
        ComponentProjectionSeed seed = semantic.projectionSeed();
        if (
            seed == null
                || !manifest.artifactSetDigest().equals(
                    seed.artifactSetDigest()
                )
                || semantic.componentCount() != seed.components().size()
        ) {
            throw mismatch(
                "semantic projection evidence does not match bound manifest"
            );
        }
        ComponentProjectionSeed.PayloadDigests digests = seed.payloadDigests();
        if (
            !payloadChecksum(manifest, BimArtifactPayloadSlot.COMPONENT_INDEX)
                .equals(digests.componentIndex())
                || !payloadChecksum(manifest, BimArtifactPayloadSlot.PROPERTIES)
                    .equals(digests.properties())
                || !payloadChecksum(manifest, BimArtifactPayloadSlot.RELATIONS)
                    .equals(digests.relations())
        ) {
            throw mismatch(
                "semantic projection evidence does not match bound manifest"
            );
        }
    }

    private static String payloadChecksum(
        BimArtifactManifestV2 manifest,
        BimArtifactPayloadSlot slot
    ) {
        return manifest.payloads().stream()
            .filter(payload -> payload.slot() == slot)
            .findFirst()
            .orElseThrow(() -> mismatch(
                "semantic projection evidence does not match bound manifest"
            ))
            .checksum();
    }

    private static IllegalArgumentException mismatch(String message) {
        return new IllegalArgumentException(message);
    }

    public static final class ValidatedManifest {

        private final BimLwV2ManifestBinder.BoundUnvalidatedManifest bound;
        private final BimArtifactSemanticValidator.ValidationResult semantic;

        private ValidatedManifest(
            BimLwV2ManifestBinder.BoundUnvalidatedManifest bound,
            BimArtifactSemanticValidator.ValidationResult semantic
        ) {
            this.bound = Objects.requireNonNull(bound, "bound");
            this.semantic = Objects.requireNonNull(semantic, "semantic");
        }

        public BimArtifactManifestV2 manifest() {
            return bound.manifest();
        }

        public ComponentProjectionSeed projectionSeed() {
            return semantic.projectionSeed();
        }

        public BimArtifactSemanticValidator.ValidationResult semanticEvidence() {
            return semantic;
        }

        public ArtifactStorePort.V2ManifestSealCommand sealCommand() {
            ArtifactStorePort.V2PayloadStageResult stage = bound.payloadStage();
            return new ArtifactStorePort.V2ManifestSealCommand(
                stage.batchHandle(),
                stage.attemptHandle(),
                stage.idempotencyKey(),
                stage,
                bound.manifest(),
                semantic.artifactSetDigest()
            );
        }
    }
}
