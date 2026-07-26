package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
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

    @Test
    void jobAndAttemptContractsSeparateDesiredTargetFromProviderFallback() {
        assertThat(recordComponentNames(BimLwV2PublicationRepository.CreateJobCommand.class))
            .contains(
                "packageSchemaVersion",
                "desiredWorkerBuildId",
                "desiredConverterVersion",
                "desiredConfigHash"
            )
            .doesNotContain("providerId");
        assertThat(recordComponentNames(BimLwV2PublicationRepository.StartAttemptCommand.class))
            .contains(
                "providerId",
                "workerBuildId",
                "converterVersion",
                "providerVersion",
                "configDigest"
            );
    }

    private static String[] recordComponentNames(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
            .map(component -> component.getName())
            .toArray(String[]::new);
    }
}
