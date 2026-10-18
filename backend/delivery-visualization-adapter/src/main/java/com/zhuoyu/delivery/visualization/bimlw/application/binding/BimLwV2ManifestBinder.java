package com.zhuoyu.delivery.visualization.bimlw.application.binding;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Rebinds one verified, binding-neutral V1 package to an exact canonical model
 * revision and produces the immutable exact-source V3 manifest data. This
 * class performs no persistence or physical object-store access.
 */
public final class BimLwV2ManifestBinder {

    private static final String EMPTY_DIGEST = "0".repeat(64);
    private static final String V1_SCHEMA = "bim-lw-artifact-set/1";
    private static final String CANDIDATE_UNBOUND = "CANDIDATE_UNBOUND";

    public BoundUnvalidatedManifest bind(
        CanonicalTarget target,
        DesiredTarget desired,
        VerifiedBimArtifactPackage candidate,
        ArtifactStorePort.V2PayloadStageResult payloadStage
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(desired, "desired");
        requireUnboundV1Candidate(candidate);
        requireCompleteCandidateCoverage(candidate);
        requireCandidateProfile(desired, candidate);
        requireCandidateSource(target, candidate);
        requireCandidateConverter(desired, candidate);
        requireCandidateConfig(desired, candidate);
        Objects.requireNonNull(payloadStage, "payloadStage");
        requireStagedArtifactsMatchCandidate(
            candidate,
            payloadStage.businessArtifacts()
        );
        List<BimArtifactManifestV2.Payload> payloads =
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> {
                    ArtifactStorePort.V2StagedArtifact staged =
                        payloadStage.businessArtifacts().get(
                            BimOutputSlot.valueOf(slot.name())
                        );
                    if (staged == null) {
                        throw new IllegalArgumentException(
                            "staged artifacts must match the exact V2 contract"
                        );
                    }
                    return new BimArtifactManifestV2.Payload(
                        slot,
                        staged.handle().value(),
                        staged.checksum(),
                        staged.sizeBytes(),
                        staged.mimeType(),
                        true
                    );
                })
                .toList();
        BimArtifactManifestV2 unsigned = manifest(
            target,
            desired,
            payloads,
            new BimArtifactDigestV3.Digests(
                EMPTY_DIGEST,
                EMPTY_DIGEST,
                EMPTY_DIGEST
            )
        );
        BimArtifactDigestV3.Digests digests = BimArtifactDigestV3.compute(unsigned);
        BimArtifactManifestV2 signed = manifest(target, desired, payloads, digests);
        return new BoundUnvalidatedManifest(
            BindingState.BOUND_UNVALIDATED,
            signed,
            BimArtifactDigestV3.verify(signed),
            payloadStage
        );
    }

    private static void requireCompleteCandidateCoverage(
        VerifiedBimArtifactPackage candidate
    ) {
        VerifiedBimArtifactPackage.VerifiedComponentCoverage coverage =
            candidate.componentCoverage();
        if (!coverage.complete()
            || coverage.expectedGeometryComponents() <= 0
            || coverage.sourceGeometryComponents()
                - coverage.excludedNonPickableComponents()
                != coverage.expectedGeometryComponents()
            || coverage.mappedGeometryComponents()
                != coverage.expectedGeometryComponents()) {
            throw new IllegalArgumentException(
                "verified candidate coverage is incomplete"
            );
        }
    }

    private static void requireStagedArtifactsMatchCandidate(
        VerifiedBimArtifactPackage candidate,
        Map<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> stagedArtifacts
    ) {
        EnumMap<BimArtifactPayloadSlot, VerifiedBimArtifactPackage.VerifiedArtifact>
            verifiedBySlot = new EnumMap<>(BimArtifactPayloadSlot.class);
        for (VerifiedBimArtifactPackage.VerifiedArtifact artifact
            : candidate.artifacts()) {
            BimArtifactPayloadSlot slot;
            try {
                slot = BimArtifactPayloadSlot.valueOf(artifact.slot().name());
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(
                    "verified candidate artifacts do not match the exact V2 contract"
                );
            }
            if (verifiedBySlot.putIfAbsent(slot, artifact) != null) {
                throw new IllegalArgumentException(
                    "verified candidate artifacts do not match the exact V2 contract"
                );
            }
        }
        if (verifiedBySlot.size() != BimArtifactPayloadSlot.requiredSlots().size()) {
            throw new IllegalArgumentException(
                "verified candidate artifacts do not match the exact V2 contract"
            );
        }
        for (Map.Entry<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> entry
            : stagedArtifacts.entrySet()) {
            BimArtifactPayloadSlot slot = BimArtifactPayloadSlot.valueOf(
                entry.getKey().name()
            );
            ArtifactStorePort.V2StagedArtifact staged = entry.getValue();
            VerifiedBimArtifactPackage.VerifiedArtifact verified =
                verifiedBySlot.get(slot);
            if (
                verified == null
                    || !Objects.equals(staged.checksum(), verified.checksum())
                    || staged.sizeBytes() != verified.sizeBytes()
                    || !Objects.equals(staged.mimeType(), verified.mimeType())
            ) {
                throw new IllegalArgumentException(
                    "staged artifact metadata does not match verified candidate"
                );
            }
        }
    }

    private static void requireCandidateProfile(
        DesiredTarget desired,
        VerifiedBimArtifactPackage candidate
    ) {
        if (desired.profile() != BimProfile.BIM_VIEW) {
            throw new IllegalArgumentException(
                "desired profile must be BIM_VIEW"
            );
        }
        if (desired.profile() != candidate.profile()) {
            throw new IllegalArgumentException(
                "candidate profile does not match desired target"
            );
        }
    }

    private static void requireCandidateConfig(
        DesiredTarget desired,
        VerifiedBimArtifactPackage candidate
    ) {
        if (!desired.configHash().equals(candidate.config().hash())) {
            throw new IllegalArgumentException(
                "candidate config does not match desired target"
            );
        }
    }

    private static void requireCandidateConverter(
        DesiredTarget desired,
        VerifiedBimArtifactPackage candidate
    ) {
        if (
            !desired.converterName().equals(candidate.converter().name())
                || !desired.converterVersion().equals(
                    candidate.converter().version()
                )
                || !desired.workerBuildId().equals(
                    candidate.converter().workerBuildId()
                )
        ) {
            throw new IllegalArgumentException(
                "candidate converter does not match desired target"
            );
        }
    }

    private static void requireCandidateSource(
        CanonicalTarget target,
        VerifiedBimArtifactPackage candidate
    ) {
        if (
            !target.sourceChecksum().equals(candidate.source().checksum())
                || target.sourceSizeBytes() != candidate.source().sizeBytes()
        ) {
            throw new IllegalArgumentException(
                "candidate source does not match canonical target"
            );
        }
    }

    private static void requireUnboundV1Candidate(
        VerifiedBimArtifactPackage candidate
    ) {
        Objects.requireNonNull(candidate, "candidate");
        if (
            !V1_SCHEMA.equals(candidate.manifestSchemaVersion())
                || !CANDIDATE_UNBOUND.equals(candidate.publicationState())
                || !candidate.platformBindingRequired()
        ) {
            throw new IllegalArgumentException(
                "only verified CANDIDATE_UNBOUND V1 package metadata may be rebound"
            );
        }
    }

    private static BimArtifactManifestV2 manifest(
        CanonicalTarget target,
        DesiredTarget desired,
        List<BimArtifactManifestV2.Payload> payloads,
        BimArtifactDigestV3.Digests digests
    ) {
        return new BimArtifactManifestV2(
            desired.manifestSchemaVersion(),
            new BimArtifactManifestV2.Binding(
                target.projectId(),
                target.modelId(),
                target.canonicalAssetUuid(),
                target.fileId(),
                target.revisionId()
            ),
            new BimArtifactManifestV2.Source(
                target.sourceObjectVersionId(),
                target.storageObjectId(),
                target.physicalObjectVersionId(),
                target.sourceChecksum(),
                target.sourceSizeBytes()
            ),
            new BimArtifactManifestV2.Converter(
                desired.converterName(),
                desired.converterVersion(),
                desired.workerBuildId()
            ),
            desired.configHash(),
            payloads,
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    public record CanonicalTarget(
        String projectId,
        String modelId,
        String canonicalAssetUuid,
        String fileId,
        String revisionId,
        String sourceObjectVersionId,
        String storageObjectId,
        String physicalObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
    }

    public record DesiredTarget(
        BimProfile profile,
        String manifestSchemaVersion,
        String converterName,
        String converterVersion,
        String workerBuildId,
        String configHash
    ) {
    }

    public enum BindingState {
        BOUND_UNVALIDATED
    }

    public record BoundUnvalidatedManifest(
        BindingState state,
        BimArtifactManifestV2 manifest,
        BimArtifactDigestV3.Digests digests,
        ArtifactStorePort.V2PayloadStageResult payloadStage
    ) {
        public BoundUnvalidatedManifest {
            if (state != BindingState.BOUND_UNVALIDATED) {
                throw new IllegalArgumentException(
                    "bound manifest must remain unvalidated until semantic verification"
                );
            }
            manifest = Objects.requireNonNull(manifest, "manifest");
            digests = Objects.requireNonNull(digests, "digests");
            payloadStage = Objects.requireNonNull(
                payloadStage,
                "payloadStage"
            );
        }
    }
}
