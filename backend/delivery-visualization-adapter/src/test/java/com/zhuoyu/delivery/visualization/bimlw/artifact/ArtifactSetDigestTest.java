package com.zhuoyu.delivery.visualization.bimlw.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArtifactSetDigestTest {

    @Test
    void derivesOneOrderIndependentDigestFromTheVerifiedManifestAndEightSlots() {
        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts =
            allEightArtifacts();
        List<VerifiedBimArtifactPackage.VerifiedArtifact> reversedArtifacts =
            new ArrayList<>(artifacts);
        java.util.Collections.reverse(reversedArtifacts);
        VerifiedBimArtifactPackage original = verifiedPackage(artifacts);
        VerifiedBimArtifactPackage reversed = verifiedPackage(reversedArtifacts);

        String digest = ArtifactSetDigest.sha256(original);

        assertThat(digest).matches("[0-9a-f]{64}");
        assertThat(ArtifactSetDigest.sha256(reversed)).isEqualTo(digest);
    }

    @Test
    void changesWhenManifestOrAnyVerifiedArtifactEvidenceChanges() {
        VerifiedBimArtifactPackage original = verifiedPackage(
            List.of(
                artifact(BimOutputSlot.FRAGMENTS_MODEL, "a".repeat(64), 101),
                artifact(BimOutputSlot.PROPERTIES, "b".repeat(64), 102)
            )
        );
        VerifiedBimArtifactPackage changedArtifact = verifiedPackage(
            List.of(
                artifact(BimOutputSlot.FRAGMENTS_MODEL, "c".repeat(64), 101),
                artifact(BimOutputSlot.PROPERTIES, "b".repeat(64), 102)
            )
        );
        VerifiedBimArtifactPackage changedManifest = withManifest(
            original,
            new VerifiedBimArtifactPackage.VerifiedManifest(
                "d".repeat(64),
                original.manifest().sizeBytes()
            )
        );

        String digest = ArtifactSetDigest.sha256(original);

        assertThat(ArtifactSetDigest.sha256(changedArtifact))
            .isNotEqualTo(digest);
        assertThat(ArtifactSetDigest.sha256(changedManifest))
            .isNotEqualTo(digest);
    }

    @Test
    void bindsSlotPathMimeChecksumAndSizeWithoutAmbiguousConcatenation() {
        VerifiedBimArtifactPackage original = verifiedPackage(
            List.of(artifact(BimOutputSlot.FRAGMENTS_MODEL, "a".repeat(64), 101))
        );
        VerifiedBimArtifactPackage changedPath = verifiedPackage(
            List.of(new VerifiedBimArtifactPackage.VerifiedArtifact(
                BimOutputSlot.FRAGMENTS_MODEL,
                "another/model.frag",
                "application/octet-stream",
                "a".repeat(64),
                101
            ))
        );
        VerifiedBimArtifactPackage changedMime = verifiedPackage(
            List.of(new VerifiedBimArtifactPackage.VerifiedArtifact(
                BimOutputSlot.FRAGMENTS_MODEL,
                "fragments_model.bin",
                "application/vnd.zhuoyu.fragments",
                "a".repeat(64),
                101
            ))
        );
        VerifiedBimArtifactPackage changedSize = verifiedPackage(
            List.of(artifact(BimOutputSlot.FRAGMENTS_MODEL, "a".repeat(64), 102))
        );

        String digest = ArtifactSetDigest.sha256(original);

        assertThat(ArtifactSetDigest.sha256(changedPath)).isNotEqualTo(digest);
        assertThat(ArtifactSetDigest.sha256(changedMime)).isNotEqualTo(digest);
        assertThat(ArtifactSetDigest.sha256(changedSize)).isNotEqualTo(digest);
    }

    private static VerifiedBimArtifactPackage verifiedPackage(
        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts
    ) {
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
            new VerifiedBimArtifactPackage.VerifiedManifest(
                "f".repeat(64),
                4096
            ),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC",
                "IFC4",
                "e".repeat(64),
                2048
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                "THAT_OPEN",
                "3.4.7",
                "0.0.77",
                "sha256:" + "1".repeat(64)
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(
                "2".repeat(64)
            ),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true,
                2,
                2,
                2,
                0,
                "IFC_VOID_FEATURES_V1",
                "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1"
            ),
            artifacts
        );
    }

    private static VerifiedBimArtifactPackage withManifest(
        VerifiedBimArtifactPackage source,
        VerifiedBimArtifactPackage.VerifiedManifest manifest
    ) {
        return new VerifiedBimArtifactPackage(
            source.manifestSchemaVersion(),
            source.profile(),
            source.publicationState(),
            manifest,
            source.source(),
            source.converter(),
            source.config(),
            source.componentCoverage(),
            new ArrayList<>(source.artifacts())
        );
    }

    private static VerifiedBimArtifactPackage.VerifiedArtifact artifact(
        BimOutputSlot slot,
        String checksum,
        long sizeBytes
    ) {
        return new VerifiedBimArtifactPackage.VerifiedArtifact(
            slot,
            slot.name().toLowerCase() + ".bin",
            "application/octet-stream",
            checksum,
            sizeBytes
        );
    }

    private static List<VerifiedBimArtifactPackage.VerifiedArtifact>
        allEightArtifacts() {
        BimOutputSlot[] slots = {
            BimOutputSlot.FRAGMENTS_MODEL,
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT,
            BimOutputSlot.THUMBNAIL_IMAGE,
            BimOutputSlot.PREVIEW_IMAGE
        };
        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts =
            new ArrayList<>(slots.length);
        for (int index = 0; index < slots.length; index++) {
            String checksum = String.valueOf((char) ('a' + index)).repeat(64);
            artifacts.add(artifact(slots[index], checksum, 101L + index));
        }
        assertThat(artifacts).hasSize(8);
        return artifacts;
    }
}
