package com.zhuoyu.delivery.visualization.bimlw.automation;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2AutoDiscoveryRepositoryContractTest {

    @Test
    void legacyIfcCandidatesRequireFourExactMimeLayersAndImmutableObjectPin()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/automation/"
                + "BimLwV2AutoDiscoveryRepository.java"
        ));

        assertThat(source)
            .contains("file.mime_type = 'application/octet-stream'")
            .contains("revision.mime_type = 'application/octet-stream'")
            .contains("object_version.content_type = 'application/octet-stream'")
            .contains("storage_object.content_type = 'application/octet-stream'")
            .contains("storage_object.exact_source_pin IS NOT NULL")
            .contains("LOWER(REPLACE(file.checksum, 'sha256:', '')) =")
            .contains("file.size_bytes = revision.size_bytes")
            .contains("revision.size_bytes = storage_object.size_bytes")
            .contains("LOWER(REPLACE(revision.checksum, 'sha256:', ''))")
            .contains("NOT EXISTS (\n              SELECT 1 FROM visualization_bim_lw_ready_pointers")
            .contains("NOT EXISTS (\n              SELECT 1 FROM visualization_bim_lw_jobs");
    }
}
