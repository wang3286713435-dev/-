package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2CanonicalSourceFenceContractTest {

    @Test
    void retryPreparationAndRecoveryShareOneAuthoritativeFence()
        throws Exception {
        Path sourceRoot = Path.of("src/main/java")
            .toAbsolutePath()
            .normalize();

        assertThat(read(sourceRoot, "BimLwV2RetryRepository.java"))
            .contains("BimLwV2CanonicalSourceFence")
            .contains("source_storage_object_id")
            .contains("source_physical_object_version_id")
            .contains("source_mime_type");
        assertThat(read(sourceRoot, "BimLwV2PublicationPreparationRepository.java"))
            .contains("BimLwV2CanonicalSourceFence")
            .contains("source_mime_type");
        assertThat(read(sourceRoot, "BimLwV2PublicationRecoveryRepository.java"))
            .contains("BimLwV2CanonicalSourceFence")
            .contains("source_storage_object_id")
            .contains("source_physical_object_version_id")
            .contains("source_mime_type");
    }

    @Test
    void authoritativeFenceLocksTheWholeCanonicalLifecycle()
        throws Exception {
        String source = Files.readString(
            Path.of("src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2CanonicalSourceFence.java"),
            StandardCharsets.UTF_8
        );

        assertThat(source)
            .contains("FROM core_projects project")
            .contains("JOIN data_model_integrations model")
            .contains("JOIN data_file_resources file")
            .contains("JOIN data_file_revisions revision")
            .contains("JOIN data_file_revision_objects source_binding")
            .contains("JOIN data_file_object_versions source_version")
            .contains("JOIN data_storage_objects source_object")
            .contains("FOR UPDATE")
            .contains("SOURCE_ACTIVE")
            .contains("OBJECT_STORED")
            .contains("MINIO")
            .contains("sourceStorageObjectId")
            .contains("physicalObjectVersionId")
            .contains("sourceChecksum")
            .contains("sourceSizeBytes")
            .contains("sourceMimeType");
    }

    private static String read(Path sourceRoot, String fileName)
        throws Exception {
        return Files.readString(
            sourceRoot.resolve(
                "com/zhuoyu/delivery/visualization/bimlw/persistence/"
                    + fileName
            ),
            StandardCharsets.UTF_8
        );
    }
}
