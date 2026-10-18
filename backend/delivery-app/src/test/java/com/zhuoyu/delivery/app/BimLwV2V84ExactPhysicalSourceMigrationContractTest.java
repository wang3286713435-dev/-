package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V84ExactPhysicalSourceMigrationContractTest {

    private static final Path V84 = Path.of(
        "src/main/resources/db/migration/"
            + "V84__bim_lw_v2_exact_physical_source_binding.sql"
    );

    @Test
    void v84FreezesTheExactPhysicalMinioObjectWithoutGuessingHistoricalRows()
        throws Exception {
        assertThat(V84).exists();
        String sql = Files.readString(V84);
        String normalized = sql.replaceAll("\\s+", " ");

        assertThat(normalized)
            .contains("ALTER TABLE visualization_bim_lw_jobs")
            .contains("ADD COLUMN source_storage_object_id BIGINT NULL")
            .contains("ADD COLUMN source_physical_object_version_id VARCHAR(255)")
            .contains("ALTER TABLE visualization_bim_lw_artifact_sets")
            .contains("FOREIGN KEY (source_storage_object_id) REFERENCES data_storage_objects (id)")
            .contains("FOREIGN KEY ( job_id, project_id, model_id, file_id, revision_id, source_object_version_id, desired_profile, source_storage_object_id, source_physical_object_version_id )")
            .contains("REFERENCES visualization_bim_lw_jobs")
            .contains("source_storage_object_id IS NULL AND source_physical_object_version_id IS NULL")
            .contains("source_storage_object_id IS NOT NULL")
            .contains("source_physical_object_version_id IS NOT NULL")
            .contains("source_storage_object_id > 0")
            .contains("CHAR_LENGTH(TRIM(source_physical_object_version_id)) > 0");
        assertThat(countOccurrences(
            normalized,
            "source_storage_object_id IS NOT NULL"
        )).isEqualTo(2);
        assertThat(countOccurrences(
            normalized,
            "source_physical_object_version_id IS NOT NULL"
        )).isEqualTo(2);
        assertThat(sql.toLowerCase())
            .doesNotContain("update visualization_bim_lw_jobs")
            .doesNotContain("update visualization_bim_lw_artifact_sets")
            .doesNotContain("bucket", "object_key", "storage_uri", "nas_path");
    }

    private static int countOccurrences(String value, String token) {
        return (value.length() - value.replace(token, "").length())
            / token.length();
    }
}
