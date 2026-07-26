package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimLwV2PublicationRepositoryContractTest {

    @Test
    void productionArtifactSetHasExactlyEightBusinessSlotsAndNoManifestSlot() {
        assertThat(BimLwV2PublicationRepository.requiredArtifactSlots())
            .containsExactlyInAnyOrder(
                "FRAGMENTS_MODEL",
                "PROPERTIES",
                "RELATIONS",
                "COMPONENT_INDEX",
                "MODEL_METADATA",
                "QUALITY_REPORT",
                "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE"
            )
            .doesNotContain("MANIFEST");
    }
}
