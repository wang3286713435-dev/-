package com.zhuoyu.delivery.visualization.bimlw.domain;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArtifactSetPolicyTest {

    @Test
    void quickThreeDimensionalOutputCannotClaimBimViewReady() {
        List<BimOutputSlot> quickSlots = List.of(
            BimOutputSlot.QUICK_3D_MODEL
        );

        assertThatCode(() -> ArtifactSetPolicy.requireReady(BimProfile.QUICK_3D, quickSlots))
            .doesNotThrowAnyException();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(BimProfile.BIM_VIEW, quickSlots))
            .withMessageContaining("BIM_VIEW");
    }

    @Test
    void duplicateOrIncompleteSlotsCannotBecomeReady() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                BimProfile.THUMBNAIL,
                List.of(
                    BimOutputSlot.THUMBNAIL_IMAGE,
                    BimOutputSlot.THUMBNAIL_IMAGE
                )
            ))
            .withMessageContaining("duplicate");

        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                BimProfile.BIM_VIEW,
                List.of(
                    BimOutputSlot.FRAGMENTS_MODEL,
                    BimOutputSlot.PROPERTIES,
                    BimOutputSlot.RELATIONS
                )
            ))
            .withMessageContaining("COMPONENT_INDEX");
    }

    @Test
    void bimViewRequiresMetadataAndQualityEvidence() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                BimProfile.BIM_VIEW,
                List.of(
                    BimOutputSlot.FRAGMENTS_MODEL,
                    BimOutputSlot.PROPERTIES,
                    BimOutputSlot.RELATIONS,
                    BimOutputSlot.COMPONENT_INDEX
                )
            ))
            .withMessageContaining("MODEL_METADATA")
            .withMessageContaining("QUALITY_REPORT");
    }

    @Test
    void bimViewRequiresListAndDetailImages() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                BimProfile.BIM_VIEW,
                List.of(
                    BimOutputSlot.FRAGMENTS_MODEL,
                    BimOutputSlot.PROPERTIES,
                    BimOutputSlot.RELATIONS,
                    BimOutputSlot.COMPONENT_INDEX,
                    BimOutputSlot.MODEL_METADATA,
                    BimOutputSlot.QUALITY_REPORT
                )
            ))
            .withMessageContaining("THUMBNAIL_IMAGE")
            .withMessageContaining("PREVIEW_IMAGE");
    }

    @Test
    void bimViewUsesExactlyEightBusinessArtifactSlotsAndAnOutOfBandManifest() {
        List<BimOutputSlot> eightBusinessSlots = List.of(
            BimOutputSlot.THUMBNAIL_IMAGE,
            BimOutputSlot.PREVIEW_IMAGE,
            BimOutputSlot.FRAGMENTS_MODEL,
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT
        );

        assertThatCode(() ->
            ArtifactSetPolicy.requireReady(BimProfile.BIM_VIEW, eightBusinessSlots)
        ).doesNotThrowAnyException();

        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                BimProfile.BIM_VIEW,
                java.util.stream.Stream.concat(
                    eightBusinessSlots.stream(),
                    java.util.stream.Stream.of(BimOutputSlot.MANIFEST)
                ).toList()
            ))
            .withMessageContaining("unexpected")
            .withMessageContaining("MANIFEST");
    }

    @Test
    void nonBimProfilesUseExactBusinessSlotsAndAnOutOfBandManifest() {
        assertThatCode(() -> ArtifactSetPolicy.requireReady(
            BimProfile.THUMBNAIL,
            List.of(BimOutputSlot.THUMBNAIL_IMAGE)
        )).doesNotThrowAnyException();
        assertThatCode(() -> ArtifactSetPolicy.requireReady(
            BimProfile.QUICK_3D,
            List.of(BimOutputSlot.QUICK_3D_MODEL)
        )).doesNotThrowAnyException();
        assertThatCode(() -> ArtifactSetPolicy.requireReady(
            BimProfile.LEGACY_BIM,
            List.of(BimOutputSlot.LEGACY_MODEL)
        )).doesNotThrowAnyException();

        for (BimProfile profile : List.of(
            BimProfile.THUMBNAIL,
            BimProfile.QUICK_3D,
            BimProfile.LEGACY_BIM
        )) {
            BimOutputSlot businessSlot = switch (profile) {
                case THUMBNAIL -> BimOutputSlot.THUMBNAIL_IMAGE;
                case QUICK_3D -> BimOutputSlot.QUICK_3D_MODEL;
                case LEGACY_BIM -> BimOutputSlot.LEGACY_MODEL;
                case BIM_VIEW -> throw new IllegalStateException("BIM_VIEW is tested separately");
            };
            assertThatIllegalArgumentException()
                .isThrownBy(() -> ArtifactSetPolicy.requireReady(
                    profile,
                    List.of(businessSlot, BimOutputSlot.MANIFEST)
                ))
                .withMessageContaining("unexpected")
                .withMessageContaining("MANIFEST");
        }
    }

    @Test
    void revitBridgeRequiresIfcMappingAndSecurityLog() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireRevitBridgeOutputs(
                List.of(BimOutputSlot.STANDARD_IFC, BimOutputSlot.REVIT_COMPONENT_MAPPING)
            ))
            .withMessageContaining("SECURITY_LOG");
    }

    @Test
    void revitBridgeAcceptsItsExactThreeBusinessOutputs() {
        assertThatCode(() -> ArtifactSetPolicy.requireRevitBridgeOutputs(
            List.of(
                BimOutputSlot.STANDARD_IFC,
                BimOutputSlot.REVIT_COMPONENT_MAPPING,
                BimOutputSlot.SECURITY_LOG
            )
        )).doesNotThrowAnyException();
    }

    @Test
    void revitBridgeRejectsAnUnexpectedFourthOutputSlot() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ArtifactSetPolicy.requireRevitBridgeOutputs(
                List.of(
                    BimOutputSlot.STANDARD_IFC,
                    BimOutputSlot.REVIT_COMPONENT_MAPPING,
                    BimOutputSlot.SECURITY_LOG,
                    BimOutputSlot.MANIFEST
                )
            ))
            .withMessageContaining("unexpected")
            .withMessageContaining("MANIFEST");
    }
}
