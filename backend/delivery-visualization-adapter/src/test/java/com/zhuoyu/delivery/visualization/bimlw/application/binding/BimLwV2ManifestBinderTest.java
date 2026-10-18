package com.zhuoyu.delivery.visualization.bimlw.application.binding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BimLwV2ManifestBinderTest {

    @Test
    void bindsOneVerifiedCandidateIntoANewImmutableV2Manifest() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        BimLwV2ManifestBinder.BoundUnvalidatedManifest result = binder.bind(
            target,
            desiredTarget(),
            verifiedCandidate(),
            payloadStage()
        );

        BimArtifactManifestV2 manifest = result.manifest();
        assertThat(manifest.manifestSchemaVersion())
            .isEqualTo(BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION);
        assertThat(manifest.binding())
            .isEqualTo(new BimArtifactManifestV2.Binding(
                target.projectId(),
                target.modelId(),
                target.canonicalAssetUuid(),
                target.fileId(),
                target.revisionId()
            ));
        assertThat(manifest.source())
            .isEqualTo(new BimArtifactManifestV2.Source(
                target.sourceObjectVersionId(),
                target.storageObjectId(),
                target.physicalObjectVersionId(),
                target.sourceChecksum(),
                target.sourceSizeBytes()
            ));
        assertThat(manifest.payloads())
            .extracting(BimArtifactManifestV2.Payload::slot)
            .containsExactlyElementsOf(BimArtifactPayloadSlot.requiredSlots());
        assertThat(result.digests())
            .isEqualTo(BimArtifactDigestV3.verify(manifest));
        assertThat(result.state())
            .isEqualTo(BimLwV2ManifestBinder.BindingState.BOUND_UNVALIDATED);
    }

    @Test
    void refusesAnAttemptToPromoteAV1ManifestThatIsNotUnboundCandidateData() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            verifiedCandidate("bim-lw-artifact-set/3", "VISUAL_READY"),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("CANDIDATE_UNBOUND")
            .hasMessageContaining("V1");
    }

    @Test
    void refusesAForgeableCandidateThatDoesNotProveCompleteCoverage() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();
        VerifiedBimArtifactPackage original = verifiedCandidate();
        VerifiedBimArtifactPackage incomplete = new VerifiedBimArtifactPackage(
            original.manifestSchemaVersion(),
            original.profile(),
            original.publicationState(),
            original.manifest(),
            original.source(),
            original.converter(),
            original.config(),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                false,
                2L,
                2L,
                1L,
                0L,
                "NONE",
                "COMPONENT_INDEX"
            ),
            original.artifacts()
        );

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            incomplete,
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("verified candidate coverage is incomplete");
    }

    @Test
    void rejectsCandidateWhoseSourceChecksumDiffersFromCanonicalTarget() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithSource(sha('f'), target.sourceSizeBytes()),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate source does not match canonical target");
    }

    @Test
    void rejectsCandidateWhoseSourceSizeDiffersFromCanonicalTarget() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithSource(
                target.sourceChecksum(),
                target.sourceSizeBytes() + 1L
            ),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate source does not match canonical target");
    }

    @Test
    void rejectsCandidateProducedByADifferentConverterThanDesiredTarget() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithConverter("OTHER_CONVERTER", "2.4.0", "sha256:" + sha('b')),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate converter does not match desired target");
    }

    @Test
    void rejectsCandidateProducedByADifferentConverterVersion() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithConverter(
                "THAT_OPEN_FRAGMENTS",
                "2.4.1",
                "sha256:" + sha('b')
            ),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate converter does not match desired target");
    }

    @Test
    void rejectsCandidateProducedByADifferentWorkerBuild() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithConverter(
                "THAT_OPEN_FRAGMENTS",
                "2.4.0",
                "sha256:" + sha('e')
            ),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate converter does not match desired target");
    }

    @Test
    void rejectsCandidateProducedWithADifferentConfiguration() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithConfig(sha('e')),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate config does not match desired target");
    }

    @Test
    void rejectsCandidateWhoseProfileDiffersFromDesiredTarget() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            candidateWithProfile(BimProfile.QUICK_3D),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("candidate profile does not match desired target");
    }

    @Test
    void rejectsAnyProfileOtherThanBimViewEvenWhenCandidateMatches() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(BimProfile.QUICK_3D),
            candidateWithProfile(BimProfile.QUICK_3D),
            payloadStage()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("desired profile must be BIM_VIEW");
    }

    @Test
    void rejectsStagedBytesWhoseChecksumDiffersFromVerifiedCandidate() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();
        String wrongChecksum = sha('f');

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            verifiedCandidate(),
            payloadStageWith(
                BimOutputSlot.FRAGMENTS_MODEL,
                wrongChecksum,
                null,
                null
            )
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("staged artifact metadata does not match verified candidate")
            .hasMessageNotContaining(wrongChecksum);
    }

    @Test
    void rejectsStagedSizeThatDiffersFromVerifiedCandidate() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        BimLwV2ManifestBinder.CanonicalTarget target = target();

        assertThatThrownBy(() -> binder.bind(
            target,
            desiredTarget(),
            verifiedCandidate(),
            payloadStageWith(
                BimOutputSlot.FRAGMENTS_MODEL,
                null,
                1_001L,
                null
            )
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("staged artifact metadata does not match verified candidate");
    }

    private static BimLwV2ManifestBinder.CanonicalTarget target() {
        return new BimLwV2ManifestBinder.CanonicalTarget(
            "project_503",
            "model_18497",
            "asset_18497",
            "file_18497",
            "revision_7",
            "source_object_version_19",
            "storage_object_29",
            "physical-v1",
            sha('a'),
            42_000L
        );
    }

    private static BimLwV2ManifestBinder.DesiredTarget desiredTarget() {
        return desiredTarget(BimProfile.BIM_VIEW);
    }

    private static BimLwV2ManifestBinder.DesiredTarget desiredTarget(
        BimProfile profile
    ) {
        return new BimLwV2ManifestBinder.DesiredTarget(
            profile,
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            "THAT_OPEN_FRAGMENTS",
            "2.4.0",
            "sha256:" + sha('b'),
            sha('c')
        );
    }

    private static VerifiedBimArtifactPackage verifiedCandidate() {
        return verifiedCandidate(
            "bim-lw-artifact-set/1",
            "CANDIDATE_UNBOUND"
        );
    }

    private static VerifiedBimArtifactPackage verifiedCandidate(
        String schemaVersion,
        String publicationState
    ) {
        return new VerifiedBimArtifactPackage(
            schemaVersion,
            BimProfile.BIM_VIEW,
            publicationState,
            new VerifiedBimArtifactPackage.VerifiedManifest(sha('d'), 4_096L),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC",
                "IFC4",
                sha('a'),
                42_000L
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                "THAT_OPEN_FRAGMENTS",
                "2.4.0",
                "0.0.66",
                "sha256:" + sha('b')
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(sha('c')),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true,
                2L,
                2L,
                2L,
                0L,
                "NONE",
                "COMPONENT_INDEX"
            ),
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> new VerifiedBimArtifactPackage.VerifiedArtifact(
                    BimOutputSlot.valueOf(slot.name()),
                    slot.defaultFileName(),
                    slot.defaultMimeType(),
                    slotChecksum(slot),
                    1_000L + slot.ordinal()
                ))
                .toList()
        );
    }

    private static VerifiedBimArtifactPackage candidateWithSource(
        String checksum,
        long sizeBytes
    ) {
        VerifiedBimArtifactPackage original = verifiedCandidate();
        return new VerifiedBimArtifactPackage(
            original.manifestSchemaVersion(),
            original.profile(),
            original.publicationState(),
            original.manifest(),
            new VerifiedBimArtifactPackage.VerifiedSource(
                original.source().format(),
                original.source().ifcSchema(),
                checksum,
                sizeBytes
            ),
            original.converter(),
            original.config(),
            original.componentCoverage(),
            original.artifacts()
        );
    }

    private static VerifiedBimArtifactPackage candidateWithConverter(
        String name,
        String version,
        String workerBuildId
    ) {
        VerifiedBimArtifactPackage original = verifiedCandidate();
        return new VerifiedBimArtifactPackage(
            original.manifestSchemaVersion(),
            original.profile(),
            original.publicationState(),
            original.manifest(),
            original.source(),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                name,
                version,
                original.converter().webIfcVersion(),
                workerBuildId
            ),
            original.config(),
            original.componentCoverage(),
            original.artifacts()
        );
    }

    private static VerifiedBimArtifactPackage candidateWithConfig(String hash) {
        VerifiedBimArtifactPackage original = verifiedCandidate();
        return new VerifiedBimArtifactPackage(
            original.manifestSchemaVersion(),
            original.profile(),
            original.publicationState(),
            original.manifest(),
            original.source(),
            original.converter(),
            new VerifiedBimArtifactPackage.VerifiedConfig(hash),
            original.componentCoverage(),
            original.artifacts()
        );
    }

    private static VerifiedBimArtifactPackage candidateWithProfile(BimProfile profile) {
        VerifiedBimArtifactPackage original = verifiedCandidate();
        return new VerifiedBimArtifactPackage(
            original.manifestSchemaVersion(),
            profile,
            original.publicationState(),
            original.manifest(),
            original.source(),
            original.converter(),
            original.config(),
            original.componentCoverage(),
            original.artifacts()
        );
    }

    private static ArtifactStorePort.V2PayloadStageResult payloadStage() {
        return payloadStageWith(null, null, null, null);
    }

    private static ArtifactStorePort.V2PayloadStageResult payloadStageWith(
        BimOutputSlot changedSlot,
        String checksum,
        Long sizeBytes,
        String mimeType
    ) {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            BimOutputSlot outputSlot = BimOutputSlot.valueOf(slot.name());
            artifacts.put(outputSlot, new ArtifactStorePort.V2StagedArtifact(
                new ArtifactStorePort.V2ArtifactHandle(
                    "bimart_" + sha(hexCharacter(slot.ordinal() + 1))
                ),
                outputSlot == changedSlot && checksum != null
                    ? checksum
                    : slotChecksum(slot),
                outputSlot == changedSlot && mimeType != null
                    ? mimeType
                    : slot.defaultMimeType(),
                outputSlot == changedSlot && sizeBytes != null
                    ? sizeBytes
                    : 1_000L + slot.ordinal()
            ));
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            new ArtifactStorePort.V2BatchHandle("bimbatch_" + sha('a')),
            new ArtifactStorePort.V2AttemptHandle("bimattempt_" + sha('b')),
            new ArtifactStorePort.V2IdempotencyKey("bimcmd_" + sha('c')),
            true,
            Map.copyOf(artifacts)
        );
    }

    private static String slotChecksum(BimArtifactPayloadSlot slot) {
        return sha(hexCharacter(slot.ordinal() + 4));
    }

    private static char hexCharacter(int value) {
        return "0123456789abcdef".charAt(value);
    }

    private static String sha(char character) {
        return String.valueOf(character).repeat(64);
    }
}
