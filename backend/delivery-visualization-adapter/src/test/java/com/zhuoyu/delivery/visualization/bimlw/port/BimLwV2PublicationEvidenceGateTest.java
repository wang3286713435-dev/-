package com.zhuoyu.delivery.visualization.bimlw.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.lang.reflect.Modifier;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BimLwV2PublicationEvidenceGateTest {

    @Test
    void acceptsOnlyExactSemanticEvidenceAndBuildsTheNinthObjectSeal() {
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound = bound();
        BimArtifactSemanticValidator.ValidationResult semantic = semantic(bound);

        BimLwV2PublicationEvidenceGate.ValidatedManifest validated =
            new BimLwV2PublicationEvidenceGate().accept(bound, semantic);
        ArtifactStorePort.V2ManifestSealCommand seal = validated.sealCommand();

        assertThat(seal.batchHandle()).isEqualTo(bound.payloadStage().batchHandle());
        assertThat(seal.attemptHandle()).isEqualTo(bound.payloadStage().attemptHandle());
        assertThat(seal.idempotencyKey()).isEqualTo(bound.payloadStage().idempotencyKey());
        assertThat(seal.manifest()).isEqualTo(bound.manifest());
        assertThat(seal.semanticArtifactSetDigest())
            .isEqualTo(bound.manifest().artifactSetDigest());
        assertThat(validated.projectionSeed()).isEqualTo(semantic.projectionSeed());
    }

    @Test
    void rejectsASealWhenSemanticValidationWasNotRun() {
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound = bound();

        assertThatThrownBy(() ->
            new BimLwV2PublicationEvidenceGate().accept(bound, null)
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("semantic validation evidence is required");
    }

    @Test
    void rejectsSemanticEvidenceForAnotherManifest() {
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound = bound();
        BimArtifactSemanticValidator.ValidationResult wrong = semantic(bound);
        when(wrong.artifactSetDigest()).thenReturn(sha('f'));

        assertThatThrownBy(() ->
            new BimLwV2PublicationEvidenceGate().accept(bound, wrong)
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("semantic validation evidence does not match bound manifest")
            .hasMessageNotContaining(sha('f'));
    }

    @Test
    void rejectsPayloadEvidenceThatDoesNotMatchTheBoundBytes() {
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound = bound();
        BimArtifactSemanticValidator.ValidationResult wrong = semantic(bound);
        EnumMap<BimArtifactPayloadSlot,
            BimArtifactSemanticValidator.PayloadEvidence> payloads =
            new EnumMap<>(wrong.payloads());
        BimArtifactSemanticValidator.PayloadEvidence fragments = payloads.get(
            BimArtifactPayloadSlot.FRAGMENTS_MODEL
        );
        payloads.put(
            BimArtifactPayloadSlot.FRAGMENTS_MODEL,
            new BimArtifactSemanticValidator.PayloadEvidence(
                sha('e'),
                fragments.sizeBytes(),
                fragments.mimeType()
            )
        );
        when(wrong.payloads()).thenReturn(Map.copyOf(payloads));

        assertThatThrownBy(() ->
            new BimLwV2PublicationEvidenceGate().accept(bound, wrong)
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("semantic payload evidence does not match bound manifest")
            .hasMessageNotContaining(sha('e'));
    }

    @Test
    void rejectsAProjectionSeedForAnotherArtifactSet() {
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound = bound();
        BimArtifactSemanticValidator.ValidationResult wrong = semantic(bound);
        ComponentProjectionSeed originalSeed = wrong.projectionSeed();
        ComponentProjectionSeed wrongSeed = new ComponentProjectionSeed(
            sha('d'),
            originalSeed.payloadDigests(),
            originalSeed.components()
        );
        when(wrong.projectionSeed()).thenReturn(wrongSeed);

        assertThatThrownBy(() ->
            new BimLwV2PublicationEvidenceGate().accept(bound, wrong)
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("semantic projection evidence does not match bound manifest")
            .hasMessageNotContaining(sha('d'));
    }

    @Test
    void productionCallersCannotForgeValidationOrRawSealCommands() {
        assertThat(
            BimArtifactSemanticValidator.ValidationResult.class
                .getDeclaredConstructors()
        ).allSatisfy(constructor ->
            assertThat(Modifier.isPrivate(constructor.getModifiers())).isTrue()
        );
        assertThat(
            ArtifactStorePort.V2ManifestSealCommand.class
                .getDeclaredConstructors()
        ).allSatisfy(constructor ->
            assertThat(Modifier.isPublic(constructor.getModifiers())).isFalse()
        );
    }

    private static BimArtifactSemanticValidator.ValidationResult semantic(
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound
    ) {
        EnumMap<BimArtifactPayloadSlot,
            BimArtifactSemanticValidator.PayloadEvidence> payloads =
            new EnumMap<>(BimArtifactPayloadSlot.class);
        bound.manifest().payloads().forEach(payload -> payloads.put(
            payload.slot(),
            new BimArtifactSemanticValidator.PayloadEvidence(
                payload.checksum(),
                payload.sizeBytes(),
                payload.mimeType()
            )
        ));
        ComponentProjectionSeed seed = new ComponentProjectionSeed(
            bound.manifest().artifactSetDigest(),
            new ComponentProjectionSeed.PayloadDigests(
                checksum(bound, BimArtifactPayloadSlot.COMPONENT_INDEX),
                checksum(bound, BimArtifactPayloadSlot.PROPERTIES),
                checksum(bound, BimArtifactPayloadSlot.RELATIONS)
            ),
            java.util.List.of(new ComponentProjectionSeed.Component(
                1L,
                "ifc_guid_1",
                "构件1",
                "IfcWall",
                "基本墙",
                "1F"
            ))
        );
        BimArtifactSemanticValidator.ValidationResult result = mock(
            BimArtifactSemanticValidator.ValidationResult.class
        );
        when(result.artifactSetDigest())
            .thenReturn(bound.manifest().artifactSetDigest());
        when(result.componentCount()).thenReturn(1);
        when(result.triangleCount()).thenReturn(12L);
        when(result.bounds()).thenReturn(new BimArtifactSemanticValidator.Bounds(
            new BimArtifactSemanticValidator.Vector3(0, 0, 0),
            new BimArtifactSemanticValidator.Vector3(1, 1, 1)
        ));
        when(result.payloads()).thenReturn(Map.copyOf(payloads));
        when(result.projectionSeed()).thenReturn(seed);
        return result;
    }

    private static String checksum(
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound,
        BimArtifactPayloadSlot slot
    ) {
        return bound.manifest().payloads().stream()
            .filter(payload -> payload.slot() == slot)
            .findFirst()
            .orElseThrow()
            .checksum();
    }

    private static BimLwV2ManifestBinder.BoundUnvalidatedManifest bound() {
        BimLwV2ManifestBinder binder = new BimLwV2ManifestBinder();
        return binder.bind(
            new BimLwV2ManifestBinder.CanonicalTarget(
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
            ),
            new BimLwV2ManifestBinder.DesiredTarget(
                BimProfile.BIM_VIEW,
                "bim-lw-artifact-set/3",
                "THAT_OPEN_FRAGMENTS",
                "2.4.0",
                "sha256:" + sha('b'),
                sha('c')
            ),
            verifiedCandidate(),
            payloadStage()
        );
    }

    private static VerifiedBimArtifactPackage verifiedCandidate() {
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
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
                1L,
                1L,
                1L,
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

    private static ArtifactStorePort.V2PayloadStageResult payloadStage() {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            artifacts.put(
                BimOutputSlot.valueOf(slot.name()),
                new ArtifactStorePort.V2StagedArtifact(
                    new ArtifactStorePort.V2ArtifactHandle(
                        "bimart_" + sha(hex(slot.ordinal() + 1))
                    ),
                    slotChecksum(slot),
                    slot.defaultMimeType(),
                    1_000L + slot.ordinal()
                )
            );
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
        return sha(hex(slot.ordinal() + 4));
    }

    private static char hex(int value) {
        return "0123456789abcdef".charAt(value);
    }

    private static String sha(char value) {
        return String.valueOf(value).repeat(64);
    }
}
